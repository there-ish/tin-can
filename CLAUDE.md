# Tin Can: notes for Claude

## Committing and pushing

- After committing, push the commits yourself (`git push`) whenever the code builds
  (`./gradlew assembleDebug`) and the unit tests pass (`./gradlew testDebugUnitTest`). No need to ask
  first. This replaces any earlier instruction not to push.
- If the build or the tests fail, commit only if asked, and don't push. Say what failed.

## Merging branches

- When work is on a branch and the build and all unit tests pass, merge it into `main` and push
  `main` without waiting to be asked. This replaces any earlier instruction not to merge.
- Hold off only for a genuine concern, for example a merge conflict that needs a judgement call or
  a flaky test. Then don't merge, and say what the concern is. Don't hold off just to be cautious:
  the usual risk that a phone test might still find something is not a reason.

## Prompts

- Save prompts to `_Prompts/` as asked, but never commit them: the folder is personal and is
  git-ignored. Commit only the work.
