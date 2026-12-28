# Contributing to 6529 Mobile

Use the [build guide](README.md) to set up your platform. For security reports, use [the disclosure instructions](SECURITY.md). For other bugs, include your app version, OS version, steps, expected result and what happened. Use a simulator or test phone without a funded wallet.

## Test a change

1. Install the locked dependencies with `npm ci --ignore-scripts`.
2. Run `npm run check:version` and `python3 scripts/check-public-build.py`. If the checks fail, compare the app identifiers, build versions and Firebase samples for both environments.
3. Run `npm run test:build-tools` with Java 21. The tests use temporary keys.
4. Follow the [platform checks](docs/release-builds.md). For a UI change, attach redacted evidence from the affected platforms and record the OS versions. List any checks you skipped and explain why.

## Submit a pull request

Branch from main. Include a regression test when you fix a bug. Keep changes to the native app separate from website changes. Follow the [review guide](REVIEWING.md) and the [code of conduct](CODE_OF_CONDUCT.md).

Sign off your own commits with `git commit -s` under the [Developer Certificate of Origin](https://developercertificate.org/). Check the diff for local files, credentials and personal information. Describe the change, the tests you ran and any effect on accounts, links, permissions or stored data.

The 6529 maintainers merge through pull requests. GitHub requires passing checks on an up-to-date branch and resolution of review conversations. A merge changes the source. Store publication follows a separate process.
