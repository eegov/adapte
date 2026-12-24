#!/usr/bin/env bash
# Adapté: merges upstream master into the sync branch. Never touches the base branch, never forces.
# Run from a full clone with the base branch checked out. Writes result, upstream and ref to GITHUB_OUTPUT.
set -euo pipefail

: "${UPSTREAM_URL:?}" "${BASE:?}" "${SYNC_BRANCH:?}" "${CONFLICTS_FILE:?}" "${GITHUB_OUTPUT:?}"

git fetch --no-tags "$UPSTREAM_URL" master
upstream=$(git rev-parse FETCH_HEAD)
short=$(git rev-parse --short "$upstream")
echo "upstream=$short" >> "$GITHUB_OUTPUT"

if git merge-base --is-ancestor "$upstream" "origin/$BASE"; then
  echo "$BASE already contains upstream $short"
  echo "result=uptodate" >> "$GITHUB_OUTPUT"
  exit 0
fi

merge() {
  if git merge --no-edit -m "$2" "$1"; then return 0; fi
  git diff --name-only --diff-filter=U > "$CONFLICTS_FILE"
  # Without unmerged files the merge failed for another reason: fail the job.
  if [ ! -s "$CONFLICTS_FILE" ]; then exit 1; fi
  git merge --abort
  echo "ref=$3" >> "$GITHUB_OUTPUT"
  echo "result=conflict" >> "$GITHUB_OUTPUT"
  exit 0
}

# Continue the existing branch: it may hold a manual conflict resolution.
if git show-ref --verify --quiet "refs/remotes/origin/$SYNC_BRANCH"; then
  git switch -C "$SYNC_BRANCH" "origin/$SYNC_BRANCH"
  merge "origin/$BASE" "chore: merge $BASE into $SYNC_BRANCH" "origin/$BASE"
else
  git switch -C "$SYNC_BRANCH" "origin/$BASE"
fi
merge "$upstream" "chore: merge upstream v2rayNG $short" "upstream/master"

git push origin "HEAD:refs/heads/$SYNC_BRANCH"
echo "result=merged" >> "$GITHUB_OUTPUT"
