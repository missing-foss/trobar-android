<!--
SPDX-FileCopyrightText: 2026 missing-foss

SPDX-License-Identifier: GPL-3.0-or-later
-->

# Contributing

This is the Android client of Trobar — the contribution guidelines,
issue tracker conventions, and dev-environment notes live in the main
server repository's `CONTRIBUTING.md` and `docs/`. Short version: open an
issue before large PRs, AI-assisted patches are fine if you say so in the PR,
`./gradlew assembleDebug` must pass, contributions are `GPL-3.0-or-later`
like the client itself.

Before opening a pull request, run `dev/verify.sh` from the repository root.
It builds the debug APK, compiles the instrumented tests, and runs the JVM
unit tests, detekt, the generated brand colours and
single-colour mark, the resource size limit, the EN/FR translation check,
the licensing (REUSE) and secret scans, and the repository's guards. It ends
in `VERIFY OK` or `VERIFY FAILED`; a step that prints `SKIP` did not run, so
read the step list rather than the last line. It does not run the instrumented
tests: they need an emulator and are run separately
(`./gradlew connectedDebugAndroidTest`).

Every dependency is locked, transitive ones included (`app/gradle.lockfile`,
`freedroidwarn/gradle.lockfile`, `buildscript-gradle.lockfile`). If you add or
change one, rewrite the lockfiles with
`./gradlew :app:dependencies :freedroidwarn:dependencies buildEnvironment --write-locks` and commit
them with your change. Otherwise the build fails, naming what isn't locked.

Every dependency and plugin is also checked by its sha256
(`gradle/verification-metadata.xml`): a downloaded file whose checksum isn't
listed, or doesn't match, fails the build. A change that adds or updates a
dependency adds its checksums in the same step as the lockfiles, with tasks
that download every artifact, not only resolve the graph:

```
./gradlew --write-verification-metadata sha256 assembleDebug testDebugUnitTest \
  assembleDebugAndroidTest detekt lintDebug :app:cyclonedxDirectBom \
  :app:dependencies :freedroidwarn:dependencies buildEnvironment --write-locks
```

Gradle adds to the file and never removes from it. Keep it that way: which
metadata files a build reads depends on what is already in its Gradle cache,
so a file regenerated from nothing can miss one that a runner with an empty
cache asks for. An entry nothing uses costs nothing.

Read the diff before committing: new entries should be the versions you
changed and what they bring in. Gradle computes the checksums from the files
it downloaded, so a file that was already wrong in your Gradle cache would be
recorded as it is. Renovate's update pull requests don't rewrite this file or
the lockfiles: they need this step by hand.

The release APK's SBOM comes from the same resolved classpath:
`./gradlew :app:cyclonedxDirectBom` writes
`app/build/sbom/trobar-<version>.apk.cdx.json`, and
`python3 dev/check_sbom.py app/build/sbom` checks it against
`app/gradle.lockfile`. CI runs both on every change.

Public issues and PRs live here on GitHub.

Pull requests opened here are reviewed and then shipped by the maintainers
rather than merged in place, so your commits may arrive under a release
commit rather than your own. Your pull request is closed with a note
crediting you when the change lands. Keep changes focused — a small pull
request with a clear rationale is much easier to take than a large one.

Contributing a translation? See [Translating Trobar](https://missing-foss.org/trobar-server/project/translations/).

Security issues: not in the public tracker — missing_foss@etik.com.
