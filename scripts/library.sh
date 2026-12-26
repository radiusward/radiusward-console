#!/usr/bin/env bash
# Copyright 2026 The radiusward Authors
# SPDX-License-Identifier: Apache-2.0
#
# Checks out a library the console is built with, for CI: scripts/library.sh <repository> <directory> [branch]
#
# Its main branch, or its branch of the same name as the console's while that one has commits main does not: a change
# across both is built and tested together, before either is merged. A branch merged already is left alone.
set -euo pipefail

repository=${1:?usage: scripts/library.sh <repository> <directory> [branch]}
directory=${2:?usage: scripts/library.sh <repository> <directory> [branch]}
branch=${3:-main}
url=${LIBRARY_URL:-https://github.com/radiusward}/$repository

git clone --quiet --branch main "$url" "$directory"
if [ "$branch" != main ] && git -C "$directory" show-ref --verify --quiet "refs/remotes/origin/$branch" \
    && ! git -C "$directory" merge-base --is-ancestor "refs/remotes/origin/$branch" refs/remotes/origin/main; then
  git -C "$directory" checkout --quiet --detach "refs/remotes/origin/$branch"
else
  branch=main
fi
echo "$repository: $branch at $(git -C "$directory" log -1 --format='%h %s')"
