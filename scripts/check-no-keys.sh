#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 CrossWalk Data
# SPDX-License-Identifier: Apache-2.0
# Fails when a file in the repository (or, with --staged, in the staged changes) holds key material or the name of a
# key service. This repository is public: real keys, key ids, KMS names and tokens are never committed, and tests make
# their keys at run time. CI runs it on every build; run it before every push:
#
#   scripts/check-no-keys.sh            every tracked file
#   scripts/check-no-keys.sh --staged   what `git commit` would add
set -euo pipefail
cd "$(dirname "$0")/.."

# PEM blocks of any kind, cloud KMS key references, cosign key URIs and common token formats
PATTERN='-----BEGIN [A-Z ]*(PRIVATE|PUBLIC) KEY|-----BEGIN CERTIFICATE|arn:aws:kms:|(awskms|gcpkms|azurekms|hashivault|k8s)://|projects/[^/ ]+/locations/[^/ ]+/keyRings/|vault\.azure\.net/keys|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|cosign\.key'

if [[ "${1:-}" == "--staged" ]]; then
  found=$(git diff --cached -U0 -- . ':(exclude)scripts/check-no-keys.sh' | grep -E '^\+' | grep -nE -- "$PATTERN" || true)
else
  found=$(git grep -nIE -- "$PATTERN" -- . ':(exclude)scripts/check-no-keys.sh' || true)
fi

if [[ -n "$found" ]]; then
  echo "$found" | sed 's/^/  /' >&2
  echo "check-no-keys: key material or a key-service name above. This repository is public; remove it." >&2
  exit 1
fi
echo "check-no-keys: no key material"
