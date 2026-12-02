# Skill: verify a change

1. `./gradlew test assembleRelease --console=plain`
2. Read the totals from `app/build/test-results/testReleaseUnitTest/*.xml` (tests, failures, errors).
3. Fix any failure before reporting; after three failed attempts on the same problem, stop and
   ask the user.
4. For a release, run `./package.sh`. It stops with an error, and leaves `dist/` empty, when the
   APK is not signed with the key in `release-cert.sha256` or the signing cannot be checked.
   `OTAGHOME_ALLOW_TEST_SIGNING=1` is for local test builds only; never use it for a release.
