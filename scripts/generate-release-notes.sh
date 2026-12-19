#!/usr/bin/env bash
set -euo pipefail

# Generates structured GitHub Release notes with categorized changes (Features,
# Bug Fixes, Improvements, Maintenance/CI), full commit log, and APK verification.
# Usage: scripts/generate-release-notes.sh <version_name> <version_code> <apk_filename> <sha256_file> <output_md>

VERSION_NAME="${1:?version_name required}"
VERSION_CODE="${2:?version_code required}"
APK_FILENAME="${3:?apk_filename required}"
SHA256_FILE="${4:?sha256_file required}"
OUTPUT_MD="${5:?output_md required}"

CURRENT_TAG="v${VERSION_NAME}"
REPO_URL="${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY:-yeartwothousandfive/mythos-library-android}"

# Find the previous semantic version tag strictly before the current tag
PREV_TAG="$(git tag --list 'v*.*.*' --sort=-v:refname | grep -Fxv "$CURRENT_TAG" | head -n 1 || true)"

if [ -n "$PREV_TAG" ]; then
    RANGE="${PREV_TAG}..HEAD"
else
    RANGE="HEAD"
fi

FEATURES=""
FIXES=""
IMPROVEMENTS=""
MAINTENANCE=""
OTHERS=""
ALL_COMMITS=""

while IFS=$'\x1f' read -r short_sha subject || [ -n "${short_sha:-}" ]; do
    [ -z "$short_sha" ] && continue
    entry="- ${subject} (\`${short_sha}\`)"
    ALL_COMMITS="${ALL_COMMITS}${entry}"$'\n'

    case "$subject" in
        feat:*|feat\(*\):*)
            clean="${subject#*: }"
            FEATURES="${FEATURES}- ${clean} (\`${short_sha}\`)"$'\n'
            ;;
        fix:*|fix\(*\):*)
            clean="${subject#*: }"
            FIXES="${FIXES}- ${clean} (\`${short_sha}\`)"$'\n'
            ;;
        perf:*|perf\(*\):*|refactor:*|refactor\(*\):*)
            clean="${subject#*: }"
            IMPROVEMENTS="${IMPROVEMENTS}- ${clean} (\`${short_sha}\`)"$'\n'
            ;;
        ci:*|ci\(*\):*|build:*|build\(*\):*|chore:*|chore\(*\):*|docs:*|docs\(*\):*|test:*|test\(*\):*|security:*|security\(*\):*)
            clean="${subject#*: }"
            MAINTENANCE="${MAINTENANCE}- ${clean} (\`${short_sha}\`)"$'\n'
            ;;
        *)
            OTHERS="${OTHERS}${entry}"$'\n'
            ;;
    esac
done < <(git log --no-merges --pretty=format:'%h%x1f%s' "$RANGE")

APK_SHA256="$(awk '{print $1}' "$SHA256_FILE" | head -n 1)"

{
    echo "# Mythos Library Android ${CURRENT_TAG}"
    echo ""
    echo "Native **Kotlin + Jetpack Compose + Material You (Material 3)** client for Mythos Library."
    echo ""
    echo "## What's Changed"
    echo ""

    if [ -n "$FEATURES" ]; then
        echo "### New Features"
        printf '%s\n' "$FEATURES"
    fi

    if [ -n "$FIXES" ]; then
        echo "### Bug Fixes"
        printf '%s\n' "$FIXES"
    fi

    if [ -n "$IMPROVEMENTS" ]; then
        echo "### Improvements & Refactoring"
        printf '%s\n' "$IMPROVEMENTS"
    fi

    if [ -n "$MAINTENANCE" ]; then
        echo "### Security, CI & Maintenance"
        printf '%s\n' "$MAINTENANCE"
    fi

    if [ -n "$OTHERS" ]; then
        echo "### Other Changes"
        printf '%s\n' "$OTHERS"
    fi

    echo "## Release Artifact & Verification"
    echo ""
    echo "| Field | Value |"
    echo "| :--- | :--- |"
    echo "| **APK File** | \`${APK_FILENAME}\` |"
    echo "| **Version** | \`${VERSION_NAME}\` (versionCode \`${VERSION_CODE}\`) |"
    echo "| **Minimum Android** | Android 8.0+ (API 26+) |"
    echo "| **Signing** | Signed Release APK (R8 minified, verified via \`apksigner\`) |"
    echo "| **SHA-256** | \`${APK_SHA256}\` |"
    echo ""
    echo "Verify integrity after downloading:"
    echo '```bash'
    echo "sha256sum -c SHA256SUMS.txt"
    echo '```'
    echo ""

    echo "<details>"
    echo "<summary>Full Commit Log</summary>"
    echo ""
    printf '%s\n' "$ALL_COMMITS"
    echo "</details>"

    if [ -n "$PREV_TAG" ]; then
        echo ""
        echo "**Full Diff:** ${REPO_URL}/compare/${PREV_TAG}...${CURRENT_TAG}"
    fi
} > "$OUTPUT_MD"
