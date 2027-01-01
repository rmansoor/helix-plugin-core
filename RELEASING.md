# Releasing helix-plugin-core

Versions follow [Semantic Versioning](https://semver.org): `MAJOR.MINOR.PATCH`, with an optional pre-release
suffix (`1.2.0-rc.1`).

- **MAJOR**: an incompatible change: a removed or changed public Java class/method or the manifest schema or the command line's options and exit codes
- **MINOR**: new, backwards-compatible functionality
- **PATCH**: backwards-compatible fixes only

## Where the version lives

`VERSION`, at the root, is the single source of truth. `main` always carries the **next** version as a
snapshot (`0.1.0-SNAPSHOT`); only a release commit, tagged `vX.Y.Z`, carries a plain version.
`scripts/version.sh` copies it into `pom.xml` and `core/pom.xml`, and CI fails when they disagree:

```
scripts/version.sh                    # 0.1.0-SNAPSHOT
scripts/version.sh set 1.0.0-SNAPSHOT # e.g. after merging a breaking change: VERSION and both poms
scripts/version.sh check              # what CI runs
scripts/version.sh next minor         # 0.2.0-SNAPSHOT
```

## Builds

| Build | When | Result |
|---|---|---|
| Pull request | each push to a pull request | the build as a workflow artifact, kept 14 days |
| Snapshot | each push to `main` | the rolling **`snapshot`** pre-release: `helix-plugin-core-X.Y.Z-SNAPSHOT.jar` and its `.sha256`, replaced on every push |
| Release | run by hand (below) | tag `vX.Y.Z` and a GitHub release with `helix-plugin-core-X.Y.Z.jar`, `helix-plugins-X.Y.Z.zip` (the command line), their `.sha256` files and generated notes |

Every build attaches a short `build-info.md`: the commit and the Java version.

## Cutting a release

**On hold:** no release is cut until the user says go (2026-12-16 decision for all plugin repositories).

1. Merge what goes in, and make sure `main` is green.
2. **Actions › release › Run workflow** on `main`:
   - **version**: empty releases `VERSION` without `-SNAPSHOT`; or give one, such as `1.0.0` or `1.1.0-rc.1`
   - **next**: where `main` goes afterwards: `minor` (default), `patch` or `major`
3. The workflow builds and tests that exact version, then pushes `Release X.Y.Z` (tagged `vX.Y.Z`) and
   `Next development version` to `main` in one atomic push, and publishes the release. If `main` moved
   during the run, the push is refused and nothing is published: run it again.

A pre-release (`X.Y.Z-rc.N`) is published as a GitHub pre-release, and `main` stays on `X.Y.Z-SNAPSHOT`.
After the push, the last step of the release job (`scripts/ensure-build.sh`, CWBA-1451) makes sure the
`helix-plugin-core` workflow has run on the commit `main` ended on (the `Next development version` commit), waits for it and
shows the result in the job summary:

- The bump commits are pushed over SSH with the release deploy key, and GitHub starts the workflow for a push made that
  way, so that run normally exists already (it also publishes the rolling `snapshot`). The step only looks for it.
- If no run appears within 90 seconds (a push made with `GITHUB_TOKEN` starts none), the step starts one with
  `workflow_dispatch`, trying 3 times with a wait between.
- A red build, or no build that could be started, fails the step. The tag and the release exist by then: the summary says
  so. Don't run the release again; fix what the build shows, or start the build by hand
  (`gh workflow run helix-plugin-core.yml --ref main`).
- Only the last commit is built. The `Release X.Y.Z` commit is the version the release job has just built and tested
  (step 2 above), and the next commit changes only `VERSION` and the poms. The workflow never starts a release, so the
  run cannot start another one.



## Version from the bump labels, dry run and approval (CWBA-1312)
Started without a version, the release workflow takes the last release tag and raises it by the highest `bump:*` label of the
pull requests merged since (`scripts/next-version.sh`; `bump:none` never produces a version; a merged PR without exactly one
bump label stops a real release). Run it with `dry-run` checked to see the version it would release: nothing is built,
committed, tagged or published, and the `release` environment is not used. A real run checks first that the GitHub
environment `release` exists and has a required reviewer (the owner creates it), builds, and then waits at the `publish` job
until the reviewer approves. Pass `version` to release a specific version.
