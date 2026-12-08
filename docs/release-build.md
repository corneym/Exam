# Windows Release Build and Upgrade

## 1. Authoritative release process

Production Windows releases are built, verified and published by the GitHub Actions workflow [`Release - Windows MSI`](../.github/workflows/release.yml). The maintainer prepares a release-only pull request, creates an annotated tag on the verified source commit, and approves publication only after isolated upgrade acceptance. A locally built installer is not required.

Use [GitHub Releases](https://github.com/corneym/Exam/releases/latest) for the latest published version and the release-specific assets. The POM, tagged source and workflow are authoritative. Historical release records retain their original versions and assets.

The MSI includes the application and a private Java runtime, not the user's database, captured Questions, examination PDFs or curriculum source documents.

| File | Responsibility |
| --- | --- |
| `pom.xml` | Authoritative application version |
| `.github/workflows/release.yml` | Tag validation, release verification, Windows packaging and publication |
| `.github/workflows/ci.yml` | Partitioned Linux non-UI and JavaFX regression testing; callable from the release workflow |
| `.github/workflows/codeql.yml` | Java security and quality scan |
| `.github/workflows/windows-msi-check.yml` | Separate manually triggered Windows packaging check, not production publication |
| `scripts/package-windows-app-image.ps1` | Java 27 application image |
| `scripts/package-windows-installer.ps1` | Windows MSI from the application image |
| `scripts/release-version.ps1` and `scripts/test-release-version.ps1` | Version validation, comparison and regression checks |
| `scripts/build-release.ps1` | Alternative local release build and local archive management; not the normal production publication path |

## 2. Prepare the release source

1. Identify the last published release and review the intervening commits and merged pull requests. Confirm the intended release contains no unfinished work.
2. Select an unused, increasing `MAJOR.MINOR.PATCH` version. New functionality normally increments MINOR; maintenance normally increments PATCH; incompatible changes normally increment MAJOR. Assess upgrade compatibility separately.
3. Create a release-only branch from the intended `main` commit. Update the top-level Maven project version, not dependency or plugin versions. Maven filters `application.properties`; packaging scripts read the version from the POM. No separate hard-coded application version is required.
4. Review the release notes, database migration chain, data safety implications and any necessary permanent documentation updates.
5. Merge the preparation PR only after required checks pass. All changes to protected `main` must go through a PR.
6. Verify the exact resulting commit, its ancestry, its POM version and its CI and CodeQL results. Confirm that neither the intended tag nor release already exists.

The version must have exactly three numeric components without leading zeroes, prerelease suffixes or build metadata. Windows Installer limits MAJOR and MINOR to 255 and PATCH to 65535. Historical two-component releases retain their original names and tags; do not rename or rebuild them. The release-version functions normalise historical two-component versions for comparisons only.

The per-user Windows MSI uses the fixed upgrade UUID `29eeeeb7-cbe8-5d98-a67f-36240572d76c`. Preserve it across normal upgrades. The installer creates a Start Menu entry. A stable UUID does not itself prove successful installation or data migration.

## 3. Trigger the remote release

Confirm the repository variable `WIX7_EULA_ACCEPTED=true` remains configured following review of the WiX licence terms. Confirm that the `release-publication` environment requires the intended manual approval and that an authorised reviewer is available. Merely naming an environment in YAML does not guarantee that a reviewer rule is configured. Confirm immutable releases remain enabled.

From Git Bash in the correct local repository, check that the working tree is clean, synchronise `main` using a fast-forward-only pull, fetch tags, and verify the intended commit and its version. Use the actual reviewed commit SHA rather than a moving branch name when tagging. For example, substitute the verified SHA and chosen unused version for the placeholders below:

~~~bash
git status
git switch main
git pull --ff-only origin main
git fetch --tags origin
git show --no-patch <verified-source-sha>
git show <verified-source-sha>:pom.xml
git ls-remote --tags origin refs/tags/vMAJOR.MINOR.PATCH
git tag -a vMAJOR.MINOR.PATCH <verified-source-sha> -m "Exam Question Bank MAJOR.MINOR.PATCH"
git rev-parse 'vMAJOR.MINOR.PATCH^{commit}'
git push origin refs/tags/vMAJOR.MINOR.PATCH
~~~

The tag lookup must succeed and return no existing ref before creating the tag. Check the local tag list as well. Stop if any prerequisite fails. Do not move, delete, force-push or reuse a published release tag. Do not manually create a GitHub Release before the workflow publishes it.

## 4. Automated verification and packaging

The tag-triggered workflow validates the tag format, annotated tag type, source ancestry on `origin/main`, Windows version limits, exact POM version and absence of an existing release. The release source is pinned to the commit resolved from the tag.

Before packaging, the workflow requires:

- The reusable Linux CI workflow: sixteen non-UI partitions and fifteen JavaFX UI partitions, checked by discovery-only coverage guards.
- Fifteen separate Windows headless JavaFX UI partitions using Monocle, matching the Linux UI partitions and Maven headless profile.
- Spotless and strict Javadoc generation (`failOnWarnings=true`).

Windows headless jobs build the pinned test-only Monocle correction for Issue #399, retain full renderer output and dependency provenance, and fail on renderer stack traces even when Maven reports success. The local headless entry point requires PowerShell 7.2+. Packaging rejects test-backend classes in application inputs and reused application images before creating an MSI. See [Windows headless testing](headless-testing.md) for generation, isolation and removal details.

The Windows packaging job runs release-version regression tests, installs pinned WiX 7.0.0 and its Util extension, builds a fresh Java 27 application image with jmods and packages that image into an MSI. It checks the matching POM/tag/installer filename and versioned JAR, the existence of the launcher, the expected unsigned status of the MSI and launcher, and the unchanged launcher SHA-256 across packaging.

The workflow uploads a candidate named `release-candidate-vMAJOR.MINOR.PATCH` for 30 days containing one MSI, `SHA256SUMS.txt` and `RELEASE-PROVENANCE.txt`. The provenance records source commit, version, tag, workflow, MSI and launcher hashes and signing state. The publication job downloads this exact candidate and verifies its checksum again.

Do not treat a successful build as an accepted production upgrade. The `release-publication` approval is the manual acceptance boundary; verify that it is actually enforced before pushing a tag.

## 5. Data safety and isolated upgrade acceptance

The default Windows configuration file and data root are:

~~~text
%LOCALAPPDATA%\Exam Question Bank Data\questionbank.properties
%LOCALAPPDATA%\Exam Question Bank Data\data
~~~

The data root is configurable; identify the actual active root rather than assuming the default. `ApplicationPaths` provides a user-home fallback when `LOCALAPPDATA` is unavailable. The source of truth is the SQLite database together with its referenced managed assets. Never share an active data root between production and Eclipse/development instances.

- Automatic backups on normal exit are database-only, with a default retention of ten in `backups/automatic/` beneath the data root.
- Use **File → Backup Now...** for a manual full backup. It includes the database and managed `subjects/` hierarchy, including managed PDFs and curriculum assets.
- Preserve `questionbank.properties`, unmanaged files and required external originals separately. A full backup does not include them. Retain the independent backup outside the active data root.
- Restore creates a full pre-restore safety backup in `backups/pre-restore/` and attempts rollback on replacement failure; abrupt interruption is not a guarantee of rollback. Keep independent recovery copies.

Before approving publication:

1. Retain the previous production MSI, an independent full backup of representative production data, and its configuration. Record the old application/schema versions, Subject and Question counts, and representative PDFs and draft/examination records where applicable.
2. Use a disposable Windows VM, separate test machine or isolated Windows profile with the previous production application installed and a restored data copy. Check the configured data root is isolated. Do not let the candidate open the authoritative production database.
3. Download the candidate from the Actions run. Verify the MSI SHA-256 against `SHA256SUMS.txt`, using the actual downloaded filename, and check the version, source commit and workflow in `RELEASE-PROVENANCE.txt`. For example, in PowerShell use `Get-FileHash -LiteralPath '<actual MSI path>' -Algorithm SHA256`.
4. Close the old application and install the candidate over the existing test installation using the same Windows account. Verify the About version, original data location and successful startup/migration to the schema version recorded by `SqliteDatabase.latestSchemaVersion()` at the release commit.
5. Check Subjects, Exams, Question counts, representative captured Question/Answer PDFs and curriculum assets, Search, existing drafts and the release-specific changed workflows. For the Sprint 25 completion release, also check random examination selection, finalisation and reservation rules, PDF preview/printing, and relevant contributor workflows using suitable test fixtures. A production copy without contributor data cannot establish contributor acceptance on its own.
6. Verify normal shutdown, backup creation and reopening. Where packaging has changed or coverage warrants it, also check fresh installation and uninstall/data preservation in the isolated environment.
7. Record the acceptance results and candidate SHA-256. Reject publication if any mandatory check fails.

Never approve an unverified candidate. Do not downgrade an upgraded database in place: older application versions may reject a newer schema. If rollback is necessary, close the application, reinstall the previous supported version as appropriate, and restore the matching pre-upgrade data and configuration using the documented recovery procedure. Retain the failed upgraded data separately for diagnosis and avoid overwriting independent backups.

## 6. Publish and verify

After acceptance, approve the pending `release-publication` deployment in GitHub Actions. The workflow publishes the MSI, checksums and provenance together using the existing tag, with generated notes and an unsigned-installer notice. It refuses an already existing release at validation.

Verify that the published release is not a draft or prerelease, is the intended latest production release, is immutable, and has the expected tag/source and all three assets. Compare the published MSI digest with the accepted candidate and checksum file. Check provenance against the recorded source and workflow. GitHub-generated source archives are not a substitute for the installer.

The maintainer can update the release description with prepared release notes after publication without changing the immutable tag or assets. Preserve accurate signing and data safety notices. See [GitHub release management](https://docs.github.com/en/repositories/releasing-projects-on-github/managing-releases-in-a-repository).

For an interrupted or failed release without an existing published release, the workflow supports manual dispatch from `main` with the original annotated tag. It still builds the original tagged source, not the current workflow commit. Use that recovery path only after diagnosing the failure; if the source itself needs correction, use a newly reviewed commit and a new release version/tag rather than silently moving the existing tag. Never replace a published release.

## 7. Upgrade production installations

After verifying publication, make a fresh independent manual full backup and preserve configuration for each authoritative installation. Close the running application and verify the published installer checksum before installing under the normal Windows user account. Do not point the application at an Eclipse data root. Verify About, successful startup, expected schema and representative existing data/assets. Complete a normal shutdown and reopen before resuming capture or other production work.

Upgrade one installation at a time. Keep the previous installer and pre-upgrade backup until the new release has been accepted in production. If an installation is subject to employer application-control policy, use the approved installation process. Synchronisation is not a substitute for independent backups.

## 8. Local tooling and signing policy

`scripts/build-release.ps1` remains available for an explicitly intended local build. It performs formatting, non-UI and headless UI tests, strict Javadoc and MSI packaging; it manages the selected POM version and archives the installer in `release-artifacts/<version>/`, refusing to overwrite an existing MSI. It defaults to incrementing PATCH when no version is specified. It does not create tags or publish releases. Do not execute it merely to change the POM version for a remote release, and do not use `-AllowDirty` for production release builds.

Version-rule regression checks can run without building an MSI:

~~~bash
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ./scripts/test-release-version.ps1
~~~

The current build has no trusted signing implementation. The MSI and launcher are unsigned. A checksum verifies integrity against the expected digest, not publisher identity. Windows or organisational controls may warn or block installation; do not disable security controls or bypass employer policy. See [Code signing policy](code-signing-policy.md) and [Issue #217](https://github.com/corneym/Exam/issues/217).

Historical records remain in the published release history and `docs/design/`, including the earlier 0.2 release record. Local archive instructions from older releases are historical, not a requirement for the tag-triggered production process.
