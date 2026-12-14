# Codebase context for model routing

Written by `/jev-route init`; edit freely. `## General` facts go with every plan;
a `## <path>` section is sent only when a planned file is under that path.

## General

- api/src is generated from openapi.yaml with api/templates; change the spec or templates, not generated files.
- Release scripts have paired tests (release-test.sh, release-notes-test.sh, store-listing-test.sh); keep them in sync with the scripts.

## api/src/

- Generated code (most files carry the header 'Please note'): make generate overwrites hand edits.

## screenshots/

- Produced by scripts/screenshots.py; do not edit by hand.

## scripts/

- screenshots.py has pure-logic tests in screenshots_test.py; update both together.
