# Signing plugin packages (CWBA-553)

Decision A5 (2026-12-22): packages are signed with cosign and a company key kept in a managed key service (a KMS
key), not keyless. Keyless signing needs the transparency log online to verify; servers without internet can't reach
it. With a held key, a server only needs the public key.

## What is signed

A package's `SHA256SUMS` lists every other file with its SHA-256. The signature, `SHA256SUMS.sig` in the package, is
what `cosign sign-blob` writes for `SHA256SUMS`: the base64 of the signature over its bytes. A reader first checks
every file against `SHA256SUMS` (`PluginPackage`), then the signature over `SHA256SUMS` (`SignatureVerifier`), so one
signature covers the whole package.

Accepted keys: ECDSA P-256 (SHA-256), P-384 (SHA-384), P-521 (SHA-512), RSA (PKCS#1 v1.5, SHA-256) and Ed25519, the
kinds cosign signs with through a key service.

## Signing in CI

Release workflows call the composite action [`.github/actions/sign-hpk`](../.github/actions/sign-hpk/action.yml) after
building the `.hpk`:

```yaml
- # sign in to the key service first (the cloud's OIDC login action); permissions: id-token: write
- uses: rmansoor/helix-plugin-core/.github/actions/sign-hpk@main
  with:
    package: dist/studio-reporting-1.0.0.hpk
    key: ${{ secrets.HELIX_PLUGIN_SIGNING_KEY }}   # the cosign key reference, kept only in the secret
```

The action signs without the transparency log, checks the signature with the key's public half, and adds
`SHA256SUMS.sig` to the package. Nothing about the key is written in any repository: not the key, its id, its
service or its address.

## Verifying

`SignatureVerifier.verify(package, trustedKeys, allowUnsigned)`:

- A package signed by an **active** trusted key passes, and the key's id is recorded with the install.
- A package with a signature that matches no active key is refused (`SIGNATURE`, exit code 5).
- A package with no signature is refused (`UNSIGNED`, exit code 5), unless `allowUnsigned` is true. That switch comes
  only from the server's or PDI's settings file, for development; no screen or API can set it. It never lets a bad
  signature through.

## The trusted-keys list

The list ships with the product (the Helix server and PDI), not in this repository:

```json
{
  "version": 1,
  "keys": [
    { "id": "<key id>", "status": "active", "publicKey": "<PEM, or base64 SubjectPublicKeyInfo>" }
  ]
}
```

Every active key is accepted. To replace a key:

1. Release N trusts both the old and the new key.
2. From release N+1, packages are signed with the new key.
3. A later release marks the old key `retired`; it verifies nothing after that.

A list with any problem (unknown version, repeated id, unknown status, a key that can't be read) is refused as a
whole, so a typo can't quietly drop a key.
