# Windows headless testing

Windows headless verification uses Monocle 21.0.2 with a local buffer-ownership correction for [Issue #399](https://github.com/corneym/Exam/issues/399). The normal Windows application uses the native display backend. Linux Xvfb verification is unchanged.

## Run tests

Use Java 27 (`JAVA_HOME`) and PowerShell 7.2 or later. From the repository root, including Git Bash on Windows:

```bash
pwsh -NoProfile -File ./scripts/test-headless-ui.ps1
pwsh -NoProfile -File ./scripts/test-headless-ui.ps1 -Suite FastUITests.java
pwsh -NoProfile -File ./scripts/test-headless-ui.ps1 -Test DescriptorComboBoxSupportTest
```

The wrapper invokes the existing `-Pheadless-ui-tests` Maven profile. All fifteen partitions, assertions and genuine pointer/gesture tests are preserved. `-StopAfterFirstFailure` retains the local release script's stop-on-first-failure behaviour.

Direct Maven headless invocations remain available for diagnostics, but bypass the correction and process-output gate. They are not the accepted Windows verification entry point. The Windows diagnostic/release workflows perform the same build, test-classpath replacement and output verification explicitly.

## Generated dependency and isolation

`scripts/build-headless-monocle.ps1` reads verified upstream jars from the Maven cache or downloads their pinned Maven Central bytes into `target/headless-monocle`. It never installs, overwrites or modifies cached artifacts.

The builder checks the POM's exact Monocle version, owning profile and test scope. `scripts/headless-monocle/upstream.json` pins SHA256s of the upstream binary jar, source jar and `Framebuffer.java`. A mismatch fails explicitly before the correction is applied.

The correction gives `Framebuffer.composePixels` a duplicate view of the incoming buffer, preserving `ByteBuffer` byte order. Pixels remain shared, but the compositor cannot change the caller's position or limit. Java 27 compiles only that class with `--release 21 -g:none -encoding UTF-8`, retaining the upstream library's target; the application's compiler release remains 27.

Every build runs the 16-case exact-pixel/source-state regression before publishing the generated jar. The jar includes complete upstream sources with the corrected file, unchanged copyright headers, the GPLv2 licence with Classpath exception and a dated local-change notice. No generated jar is committed.

Fixed entry ordering, storage method, timestamps and attributes make builds byte-reproducible with the same compiler. `provenance.json` records upstream hashes, compiler/options and output hash. Identical bytes across arbitrary compiler vendors or updates are not promised.

Only Surefire's test classpath replaces the original Monocle:

```text
-Dmaven.test.dependency.excludes=org.testfx:openjfx-monocle
-Dmaven.test.additionalClasspath=<generated corrected jar>
```

The POM remains test-scoped. Runtime dependency collection excludes Monocle even when the headless profile is active. App-image and MSI scripts also inspect jar contents and reject Monocle/TestFX/correction classes, including renamed jars and existing images reused for MSI creation. The correction must never enter production dependencies, application images or installers.

Temporary compilation directories remain under `target` until Maven clean. Do not run concurrent builders in the same checkout; GitHub Actions jobs use separate checkouts.

## Rendering failure detection

Complete Maven stdout/stderr stays visible and is retained in `target/ui-verification/maven.log`. After the process exits, `Assert-JavaFxProcessOutput` rejects known renderer/backend stack frames even when Maven exits zero and prints `BUILD SUCCESS`, including late teardown output. It also rejects failed processes and missing/incomplete logs. The gate does not filter or rewrite the retained log.

This is targeted renderer verification, not universal background-error detection. Unknown failure paths outside the checked stacks and child-process output redirected to separate files are not claimed to be covered. Never suppress exceptions or weaken assertions to obtain a green result.

Windows CI retains Surefire reports, full process output and correction provenance even on failure.

## Focused regression checks and diagnostics

```bash
pwsh -NoProfile -File ./scripts/test-headless-monocle.ps1
pwsh -NoProfile -File ./scripts/test-javafx-output-verification.ps1
```

These exercise reproducible builds, original-versus-corrected compositor behaviour, version/scope/profile and tampering rejection, source/licence retention, production packaging exclusion and exception detection. They do not run the application suites.

Standalone JavaFX probes are retained in `scripts/diagnostics/headless-rendering`. `run-probe.ps1` uses the original cached Monocle by default; `-MonocleJar` selects a generated correction for comparison. It records normal process completion separately from logged exceptions. A zero diagnostic exit is not a rendering pass. Rendering progression depends on observed geometry/layout across pulses; this is not treated as proof of pixel-upload completion.

Native drag/drop cleanup remains a separate Monocle limitation. Built-in JavaFX Headless has its own clipping/capability limitations and is not an approved replacement. The application's ordinary pointer-based region selection is unchanged.

## Upgrade and removal strategy

1. Treat a pin/version failure as a review boundary. Never merely refresh hashes or relax the guard to make an upgrade pass.
2. Inspect the upstream fix and released artifact. Test the unmodified release with repeated resize/popup probes and the direct compositor regression. Require correct pixels, preserved buffer state and clean complete output, not just successful exit codes.
3. Verify descriptor and genuine gesture workflows, all Windows/Linux CI partitions and the applicable native application acceptance checks.
4. Once the unmodified release meets the requirements, update the test dependency and remove the correction builder, pins, correction-specific helpers and old-version negative-control expectations. Remove the two Surefire replacement arguments from the wrapper and Windows workflows.
5. Retain the renderer output gate, logs, production packaging exclusions, minimal JavaFX reproducer and useful regression coverage. A backend migration needs separate approval and capability verification.
6. Record the exact upstream version, evidence and removal decision on Issue #399 or an authorised follow-up issue.

The local correction is maintenance debt until that removal is verified. Upstream reports and PR/merge approval remain separate decisions.
