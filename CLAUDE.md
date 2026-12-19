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

## Docs index

- Keep `docs/INDEX.md` current: a map of every markdown doc in the repo, with its path, one line on
  what it covers, its area, and its status (current / behind / superseded / stale).
- When a build adds, replaces or retires a doc, update that doc's line in the same commit. Touch
  only the affected entries.

## Overview page

- At the end of each build, overwrite this project's page at `~/dev/overview/pages/tin-can.md`
  (create the folders if missing). Keep it short: status, next steps, what's waiting on Matt, and a
  link to this repo's `docs/INDEX.md`. Overwrite it; don't append.
- `~/dev/overview` is a file-based Logseq graph: write plain Logseq-style markdown bullets. It isn't
  a git repo; don't commit it.
