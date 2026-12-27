<!--
Fill out the following sections, and delete any that don't apply.
-->

## Summary

<!-- One or two sentences: what does this PR do? -->

## Type of change

- [ ] Bug fix (non-breaking)
- [ ] New feature (non-breaking)
- [ ] Breaking change (SemVer-MINOR pre-1.0 / SemVer-MAJOR post-1.0)
- [ ] Documentation only
- [ ] Infrastructure / CI / build

## Related issue / discussion

<!-- Fixes #123 / Refs #456 -->

## Affirmations

- [ ] All commits are signed off for the DCO (`git commit -s`).
- [ ] I have read [`CONTRIBUTING.md`](../CONTRIBUTING.md).
- [ ] If this changes the public API, I ran `./kotlin do updateAbi -m kim4` **on macOS** after `./kotlin build` and committed the regenerated `api/` dumps.
- [ ] If this changes what the decoder returns, `ReferenceCorpusTest` still passes, and I did **not** hand-edit a generated file.
- [ ] If this regenerates the fixtures or tables, it is from an im4 commit named in `scripts/README.md`, in a commit of its own.
- [ ] A consumer-visible change has a `changelog.d/` fragment, and `CHANGELOG.md` is untouched.

## How was this verified?

<!-- Which targets ran the suite, and on which host. Cross-compiling a target is not testing it. -->

## Notes for reviewers

<!-- Tricky areas, open questions, follow-ups. -->
