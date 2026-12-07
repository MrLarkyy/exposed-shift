# Security policy

## Supported versions

Only the latest release (0.2.0 at the moment) and the `main` branch are supported; a fix lands on `main` and ships
in the next release.

## Reporting a vulnerability

Please report a vulnerability privately:

1. Open the repository's **Security** tab.
2. Choose **Report a vulnerability** and describe the problem.

If the button is missing, private reporting is not enabled at the moment. Open a
[private contact request](https://github.com/MrLarkyy/exposed-shift/issues/new?template=private_contact.yml) instead. It is a public issue, so say only how a
maintainer can reach you and put no detail of the vulnerability in it. The maintainer replies with a private channel,
and you send the details there.

Do not report a vulnerability in a public issue, a pull request or a discussion.

Include the exposed-shift version or commit, the Exposed version, the database and its version, and the steps to
reproduce. Never paste a JDBC URL with credentials, passwords, tokens or the content of a production history table;
replace them with placeholders.

You can expect an answer in a reasonable time. The maintainer will confirm the problem, prepare a fix and credit you
in the changelog if you wish.

Problems that are not vulnerabilities, such as a failing migration or a wrong checksum message, belong in the normal
[issue tracker](https://github.com/MrLarkyy/exposed-shift/issues).
