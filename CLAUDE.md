# Tin Can: notes for Claude

## Committing and pushing

- After committing, push the commits yourself (`git push`) whenever the code builds
  (`./gradlew assembleDebug`) and the unit tests pass (`./gradlew testDebugUnitTest`). No need to ask
  first. This replaces any earlier instruction not to push.
- If the build or the tests fail, commit only if asked, and don't push. Say what failed.
