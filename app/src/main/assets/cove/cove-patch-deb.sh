#!/data/data/com.cove/files/usr/bin/bash
# COVE_PATCHER_VERSION=1
# Cove client-side deb patcher: rewrites a stock Termux .deb for the
# com.cove prefix before dpkg unpacks it (rename tar payload tree,
# length-preserving content/symlink/DEBIAN patch, rebuild, atomic replace).
#
# Usage:
#   cove-patch-deb.sh --apt-hook   # deb paths on stdin, one per line
#   cove-patch-deb.sh <deb>...     # patch deb files in place
#
# Env overrides (used by host tests):
#   COVE_OLD_PREFIX  (default /data/data/com.termux)
#   COVE_NEW_PREFIX  (default /data/data/com.cove)
#   COVE_TOOL_PATH   (dir prepended to PATH; default: <prefix>/bin
#                     derived from this script's real location)
set -eu
set -o pipefail

OLD_PREFIX="${COVE_OLD_PREFIX:-/data/data/com.termux}"
NEW_PREFIX="${COVE_NEW_PREFIX:-/data/data/com.cove}"

# Tool lookup: prefer the Cove prefix's bin (script lives in
# $PREFIX/libexec/cove/), unless the caller pinned COVE_TOOL_PATH.
if [ -n "${COVE_TOOL_PATH:-}" ]; then
    PATH="$COVE_TOOL_PATH:$PATH"
else
    SCRIPT_PATH="$(readlink -f -- "$0")"
    SCRIPT_DIR="$(dirname -- "$SCRIPT_PATH")"
    PREFIX_DIR="$(dirname -- "$(dirname -- "$SCRIPT_DIR")")"
    PATH="$PREFIX_DIR/bin:$PATH"
fi
export PATH

# Regex-escaped old prefix for sed (dots are literal).
SED_OLD="${OLD_PREFIX//./\\.}"

CURRENT_DEB=""
WORK=""
SCRATCH=""

cleanup_tree() {
    local d="$1"
    if [ -n "${d:-}" ] && [ -d "${d:-}" ]; then
        # Payload dirs may be read-only (0555); make them removable.
        find "$d" -type d -exec chmod u+w {} + 2>/dev/null || true
        rm -rf "$d" || true
    fi
}

cleanup() {
    cleanup_tree "${WORK:-}"
    cleanup_tree "${SCRATCH:-}"
}
trap cleanup EXIT

fail() {
    echo "cove-patch-deb: ${CURRENT_DEB:-?}: $1" >&2
    exit 1
}

# rewrite_file_in_place <file>: length-preserving sed rewrite through the
# existing inode (preserves mode + hardlinks), mtime restored afterwards.
rewrite_file_in_place() {
    local file="$1"
    local mode mtime tmp
    mode="$(stat -c %a -- "$file")"
    mtime="$(stat -c %Y -- "$file")"
    if [ ! -w "$file" ]; then
        chmod u+w -- "$file"
    fi
    tmp="$SCRATCH/rewrite-tmp"
    sed -e "s|${SED_OLD}/|${NEW_PREFIX}/./|g" \
        -e "s|${SED_OLD}|${NEW_PREFIX}/.|g" \
        -- "$file" > "$tmp" || fail "sed failed on $file"
    cat "$tmp" > "$file" || fail "cannot write back $file"
    chmod "$mode" -- "$file" || fail "cannot restore mode on $file"
    touch -d "@$mtime" -- "$file" || fail "cannot restore mtime on $file"
}

# patch_regular_tree <root>: rewrite every regular file under <root> that
# contains the old prefix. Second arg "skip-md5sums" excludes */md5sums.
patch_regular_tree() {
    local root="$1"
    local skip_md5sums="${2:-}"
    local hits="$SCRATCH/hits"
    local grc=0
    local f
    if [ ! -d "$root" ]; then
        return 0
    fi
    : > "$hits"
    grep -rlZ -- "$OLD_PREFIX" "$root" > "$hits" || grc=$?
    if [ "$grc" -gt 1 ]; then
        fail "grep failed scanning $root"
    fi
    while IFS= read -r -d '' f; do
        if [ "$skip_md5sums" = "skip-md5sums" ]; then
            case "$f" in
                */md5sums) continue ;;
            esac
        fi
        rewrite_file_in_place "$f"
    done < "$hits"
}

# retarget_symlinks <root>: rewrite absolute symlink targets containing
# the old prefix; restore link mtime (best effort).
retarget_symlinks() {
    local root="$1"
    local hits="$SCRATCH/links"
    local target new_target mtime f parent_dir parent_mode
    if [ ! -d "$root" ]; then
        return 0
    fi
    find "$root" -type l -print0 > "$hits" || fail "find failed scanning $root"
    while IFS= read -r -d '' f; do
        target="$(readlink -- "$f")" || continue
        case "$target" in
            *"$OLD_PREFIX"*) : ;;
            *) continue ;;
        esac
        mtime="$(find "$f" -maxdepth 0 -printf '%T@' 2>/dev/null | cut -d. -f1)"
        new_target="$(printf '%s' "$target" | sed \
            -e "s|${SED_OLD}/|${NEW_PREFIX}/./|g" \
            -e "s|${SED_OLD}|${NEW_PREFIX}/.|g")" || fail "sed failed on symlink $f"
        parent_dir="$(dirname -- "$f")"
        parent_mode="$(stat -c %a -- "$parent_dir")" || fail "cannot stat $parent_dir"
        chmod u+w -- "$parent_dir" || fail "cannot chmod parent dir $parent_dir"
        rm -f -- "$f" || fail "cannot replace symlink $f"
        ln -s -- "$new_target" "$f" || fail "cannot recreate symlink $f"
        chmod "$parent_mode" -- "$parent_dir" || true
        if [ -n "$mtime" ]; then
            touch -h -d "@$mtime" -- "$f" 2>/dev/null || true
        fi
    done < "$hits"
}

# regenerate_md5sums: (re)write DEBIAN/md5sums over the patched tree in
# the "hash<two spaces>data/data/com.cove/..." form dpkg uses.
regenerate_md5sums() {
    local out="$WORK/DEBIAN/md5sums"
    local f rel hash
    : > "$out" || fail "cannot write md5sums"
    (cd "$WORK" && find . -path ./DEBIAN -prune -o -type f -print0 | sort -z) > "$SCRATCH/files" \
        || fail "find failed listing payload"
    while IFS= read -r -d '' f; do
        rel="${f#./}"
        hash="$(md5sum -- "$WORK/$rel" | cut -d' ' -f1)" || fail "md5sum failed on $rel"
        printf '%s  %s\n' "$hash" "$rel" >> "$out" || fail "cannot write md5sums"
    done < "$SCRATCH/files"
}

# deb_needs_patch <deb>: true iff payload member names or control
# contents still reference the old prefix.
deb_needs_patch() {
    local deb="$1"
    local members
    members="$(dpkg-deb --fsys-tarfile "$deb" 2>/dev/null | tar tf - 2>/dev/null)" \
        || fail "cannot list deb contents (corrupt .deb?)"
    case "$members" in
        *"$OLD_PREFIX"*) return 0 ;;
    esac
    # NOTE: capture then substring-match — piping into `grep -q` under
    # pipefail would report failure via SIGPIPE once grep exits early.
    local ctrl_dump
    ctrl_dump="$(dpkg-deb --ctrl-tarfile "$deb" 2>/dev/null | tar -xOf - 2>/dev/null)" \
        || fail "cannot read control.tar"
    case "$ctrl_dump" in
        *"$OLD_PREFIX"*) return 0 ;;
    esac
    # Content scan: old-prefix strings inside payload files (streaming;
    # pipefail disabled in this subshell since dpkg-deb -I already
    # established integrity and extraction failures abort later).
    if (set +o pipefail; dpkg-deb --fsys-tarfile "$deb" 2>/dev/null \
        | tar -xOf - 2>/dev/null | grep -a -q -m 1 -F -- "$OLD_PREFIX"); then
        return 0
    fi
    # Symlink targets appear only in the verbose listing.
    if (set +o pipefail; dpkg-deb --fsys-tarfile "$deb" 2>/dev/null \
        | tar tvf - 2>/dev/null | grep -q -F -- "$OLD_PREFIX"); then
        return 0
    fi
    return 1
}

# pick_tmp_base: $TMPDIR when set and writable, else $PREFIX/tmp for the
# installed libexec/cove layout, else /tmp.
pick_tmp_base() {
    if [ -n "${TMPDIR:-}" ] && [ -d "$TMPDIR" ] && [ -w "$TMPDIR" ]; then
        printf '%s\n' "$TMPDIR"
        return 0
    fi
    if [ "$(basename -- "${SCRIPT_DIR:-}")" = "cove" ] \
        && [ "$(basename -- "$(dirname -- "${SCRIPT_DIR:-}")")" = "libexec" ]; then
        local d="${PREFIX_DIR:-}/tmp"
        if mkdir -p "$d" 2>/dev/null && [ -w "$d" ]; then
            printf '%s\n' "$d"
            return 0
        fi
    fi
    printf '%s\n' /tmp
}

patch_one_deb() {
    local deb="$1"
    local old_rel new_rel tmpdeb members orig_mode
    CURRENT_DEB="$deb"

    dpkg-deb -I "$deb" >/dev/null 2>&1 || fail "not a readable .deb"
    if ! deb_needs_patch "$deb"; then
        return 0
    fi

    local tmp_base
    tmp_base="$(pick_tmp_base)"
    WORK="$(mktemp -d "$tmp_base/cove-patch-deb.XXXXXX")" \
        || fail "cannot create work directory"
    SCRATCH="$(mktemp -d "$tmp_base/cove-patch-scratch.XXXXXX")" \
        || fail "cannot create scratch directory"

    dpkg-deb -e "$deb" "$WORK/DEBIAN" >/dev/null 2>&1 \
        || fail "cannot extract control.tar"
    dpkg-deb --fsys-tarfile "$deb" | tar -xpf - -C "$WORK" \
        || fail "cannot extract data.tar (corrupt .deb?)"

    old_rel="${OLD_PREFIX#/}"
    new_rel="${NEW_PREFIX#/}"
    if [ -d "$WORK/$old_rel" ]; then
        if [ -e "$WORK/$new_rel" ]; then
            fail "deb contains both old and new prefix trees; refusing to guess merge"
        fi
        mv -- "$WORK/$old_rel" "$WORK/$new_rel" || fail "cannot rename payload tree"
    fi

    # Patch every payload root (all top-level dirs except DEBIAN).
    local root
    for root in "$WORK"/*/; do
        [ -d "$root" ] || continue
        root="${root%/}"
        case "$root" in
            "$WORK/DEBIAN") continue ;;
        esac
        patch_regular_tree "$root"
        retarget_symlinks "$root"
    done

    patch_regular_tree "$WORK/DEBIAN" skip-md5sums
    if [ -f "$WORK/DEBIAN/md5sums" ]; then
        regenerate_md5sums
    fi

    # Residual scan: nothing may still reference the old prefix.
    local residual=""
    for root in "$WORK"/*/; do
        [ -d "$root" ] || continue
        if [ -z "$residual" ]; then
            residual="$(grep -rl -- "$OLD_PREFIX" "${root%/}" 2>/dev/null || true)"
        fi
    done
    if [ -n "$residual" ]; then
        fail "old prefix remains in: $(printf '%s' "$residual" | head -n 1)"
    fi

    orig_mode="$(stat -c %a -- "$deb")"
    tmpdeb="$(mktemp "$(dirname -- "$deb")/.cove-patch.XXXXXX")" \
        || fail "cannot create temp deb in deb directory"
    rm -f -- "$tmpdeb" || fail "cannot clear temp deb path"
    # Termux debs ship maintainer scripts mode 0644, but dpkg-deb --build
    # refuses non-executable scripts. dpkg chmods them executable at
    # install time anyway, so normalising here is behaviour-preserving.
    local script_name
    for script_name in postinst preinst postrm prerm config; do
        if [ -f "$WORK/DEBIAN/$script_name" ]; then
            chmod 0755 -- "$WORK/DEBIAN/$script_name" \
                || fail "cannot chmod DEBIAN/$script_name"
        fi
    done
    if ! dpkg-deb --build -Zxz "$WORK" "$tmpdeb" >"$SCRATCH/build.log" 2>&1; then
        fail "dpkg-deb --build failed: $(tail -n 1 "$SCRATCH/build.log")"
    fi
    dpkg-deb -I "$tmpdeb" >/dev/null 2>&1 || fail "rebuilt deb does not parse"
    members="$(dpkg-deb --fsys-tarfile "$tmpdeb" 2>/dev/null | tar tf - 2>/dev/null)" \
        || fail "cannot list rebuilt deb"
    case "$members" in
        *"$OLD_PREFIX"*) fail "rebuilt deb still references old prefix" ;;
    esac
    if (set +o pipefail; dpkg-deb --fsys-tarfile "$tmpdeb" 2>/dev/null \
        | tar tvf - 2>/dev/null | grep -q -F -- "$OLD_PREFIX"); then
        fail "rebuilt deb still references old prefix (symlink target?)"
    fi
    chmod "$orig_mode" -- "$tmpdeb" || fail "cannot restore deb mode"
    mv -f -- "$tmpdeb" "$deb" || fail "cannot replace deb"

    cleanup_tree "$WORK"
    cleanup_tree "$SCRATCH"
    WORK=""
    SCRATCH=""
    echo "cove-patch-deb: patched $deb" >&2
}

main() {
    local debs=()
    local line
    if [ "${1:-}" = "--apt-hook" ]; then
        while IFS= read -r line || [ -n "$line" ]; do
            if [ -n "$line" ]; then
                debs+=("$line")
            fi
        done
    else
        debs=("$@")
    fi
    if [ "${#debs[@]}" -eq 0 ]; then
        if [ "${1:-}" = "--apt-hook" ]; then
            return 0
        fi
        echo "usage: cove-patch-deb.sh [--apt-hook] <deb>..." >&2
        return 2
    fi
    local deb
    for deb in "${debs[@]}"; do
        patch_one_deb "$deb"
    done
}

main "$@"
