@~/.agents/instructions/agents.md
@./README.md
@./memory.md
@../rabbit-ears/AGENTS.md

- Red-green: write the failing test first, then the minimum code. Unit and
  end-to-end tests are both first class. Judge coverage by the defects
  caught at seams: the API boundary, device capability parsing, downloads
  against a real server.
- Comments explain intent, invariants and side effects of non-obvious code.
  Never what the code does, never history or rationale.
- No Markdown beyond `README.md`, `AGENTS.md`, `memory.md` and
  `docs/manual-checks.md`. No ADRs, no decision logs.
- Never edit `openapi.yaml` (`make spec` replaces it whole) or
  `api/src/main/kotlin` (`make generate` regenerates it). The app may assume
  the API of the spec's `info.version`, the server release it is built and
  tested against.
- The app's version is `M.m.N`, its `versionName`. `M.m` is stated once,
  in `versionName` in `app/build.gradle.kts`, and only the owner raises it;
  nothing automated does. `N`, also the `versionCode`, is
  `git rev-list --count HEAD`, read by Gradle at build time and never
  committed. A shipped bundle or a tag needs full history; a shallow clone
  builds with a wrong `N`.
- Store temporal values as UTC instants.
