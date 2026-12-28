# Contributing to 6529 Mobile

## Choose the repository

A Wave can open at the wrong position because the app parsed the link incorrectly, the website routed it elsewhere or the selected account changed. Start by identifying which component made the decision.

| Repository | Examples |
| --- | --- |
| [Mobile](README.md#source-guide) | App links on cold start, native permission requests, Capacitor plugins and build variants |
| [Web](https://github.com/6529-Collections/6529seize-frontend) | Wave rendering, website navigation and the JavaScript that calls installed plugins |
| [Client](https://github.com/6529-Collections/6529-client) | Account selection and destination checks in the [staging reader](docs/reader.md) |

When a change spans repositories, link the pull requests and explain what happens when the website updates before the app.

## Reproduce the problem

Use the [build guide](README.md#build-the-app) to set up your platform. For security reports, use [the disclosure instructions](SECURITY.md). For other bugs, include the app version, OS version, environment, website revision if known, steps, expected result and what happened. Say whether the app was already open. Use a simulator or test phone without a funded wallet.

## Test a change

1. Install the locked dependencies with `npm ci --ignore-scripts`.
2. Run `npm run check:version` and `python3 scripts/check-public-build.py`. If the checks fail, compare the app identifiers, build versions and Firebase samples for both environments.
3. Run `npm run test:build-tools` with Java 21. The tests use temporary keys.
4. Follow the [platform checks](docs/release-builds.md). For a UI change, attach redacted evidence from the affected platforms and record the OS versions. List any checks you skipped and explain why.

## Submit a pull request

Branch from main. Include a regression test when you fix a bug. Keep changes to the native app separate from website changes. Follow the [review guide](REVIEWING.md) and the [code of conduct](CODE_OF_CONDUCT.md).

Sign off your own commits with `git commit -s` under the [Developer Certificate of Origin](https://developercertificate.org/). Check the diff for local files, credentials and personal information. Describe the change, the tests you ran and any effect on accounts, links, permissions or stored data.

The 6529 maintainers merge through pull requests. GitHub requires passing checks on an up-to-date branch and resolution of review conversations. A merge changes the source. Store publication follows a separate process.
