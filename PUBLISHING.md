# Publishing the plugin and the extension

Status on 2026-12-17: 5.1.5 was the first version the workflow published: the extension to the Visual
Studio Marketplace, and the files to a GitHub release (its plugin had been uploaded by hand). The token of
JetBrains Marketplace and the signing key are secrets of the environment `release` since then, so the next
tag uploads the plugin too; that step has not run yet. Open VSX is not set up.

## How it works

Pushing a version tag runs `.github/workflows/publish.yml`. The tag gives the version of both the plugin
and the extension, and its minor number says which channel:

| Tag | Channel | JetBrains Marketplace | Visual Studio Marketplace / Open VSX |
|---|---|---|---|
| `v5.2.0` (even minor) | release | default (stable) channel | regular version |
| `v5.1.3` (odd minor) | beta | channel `beta` | pre-release version |

Odd and even because Visual Studio Code takes only `major.minor.patch` and offers the highest version, so
a beta has to be a number of its own that a later release is above. With this scheme the betas before the
first new release are 5.1.x and the first stable one is 5.2.0 (5.0.0 is skipped).

The workflow:

1. runs the tests (`tests.yml`);
2. builds the plugin in a job that cannot publish, then `./gradlew publishPlugin -PchelperVersion=<version>
   [-PchelperChannel=beta]` in one that has the token;
3. packages the extension with that version in a job that cannot publish, then `vsce publish --oidc` and
   `ovsx publish` (with `--pre-release` for a beta) from jobs that only take the package;
4. creates a GitHub release with the plugin zip and the vsix (the zip there is the unsigned build; the one
   JetBrains Marketplace gets is built again by the upload and signed, if a key is given).

A marketplace whose secret or switch is missing is skipped, so the steps below can be done one at a time.

## To do

### JetBrains Marketplace

- [x] Create a token at <https://plugins.jetbrains.com/author/me/tokens> and add it as the secret
      `PUBLISH_TOKEN` (of the environment `release`).
- [x] Optional, signing (an unsigned plugin shows a warning when it is installed). Generate a key and a
      certificate:

      ```
      openssl genpkey -aes-256-cbc -algorithm RSA -out private_encrypted.pem -pkeyopt rsa_keygen_bits:4096
      openssl rsa -in private_encrypted.pem -out private.pem
      openssl req -key private.pem -new -x509 -days 365 -out chain.crt
      ```

      and add, Base64-encoded, `chain.crt` as the secret `CERTIFICATE_CHAIN`, `private.pem` as
      `PRIVATE_KEY`, and the password as `PRIVATE_KEY_PASSWORD`.
- [ ] Tell beta users the repository to add under Settings → Plugins → Manage Plugin Repositories:
      `https://plugins.jetbrains.com/plugins/beta/list`.

The plugin is on the Marketplace already, so the rule that the first upload is manual is met. One version
cannot be uploaded twice. Updates reach users after JetBrains has verified them.

### Visual Studio Marketplace

- [x] Create a publisher at <https://marketplace.visualstudio.com/manage>.
- [x] Put its id into `vscode/package.json` as `publisher` (`EgorKulikov`).
- [x] In the publisher, Trusted Publishing → Create: repository owner `EgorKulikov`, repository
      `idea-chelper`, workflow `publish.yml`, environment `release` (the job that publishes runs in the
      environment of that name, see "Who may publish", and the Marketplace checks it).
- [x] Set the repository variable `VSCODE_MARKETPLACE` to `true`.

No token is involved: the workflow proves who it is (`id-token: write`, `vsce publish --oidc`). That option
came with vsce 4, which needs Node 22; the workflow runs that version by name (`npx @vscode/vsce@4.1.1`),
while the extension is developed with the older one of `vscode/package.json`. Publishing
with an Azure DevOps token is on its way out: global tokens are retired on January 27, 2027 according to
Microsoft's blog (the Visual Studio Code documentation still says December 1, 2026).

### Open VSX (VSCodium, Cursor and other forks)

- [ ] An eclipse.org account whose GitHub user name is yours; log in to <https://open-vsx.org> with GitHub,
      "Log in with Eclipse", and agree to the publisher agreement.
- [ ] A token at <https://open-vsx.org/user-settings/tokens>; add it as the secret `OVSX_TOKEN`.
- [ ] `npx ovsx create-namespace <publisher id> -p <token>`.

Not confirmed, as it has not run: that `ovsx publish` takes `--pre-release`. If it does not, the workflow
step for a beta fails and that flag has to go.

### Before the first release of the extension

- [x] A licence file: MIT, `LICENSE` here and in `vscode/`.
- [ ] An icon of 128×128 or more (`icon` in `vscode/package.json`).
- [ ] Decide: are odd/even minors fine, with 5.2.0 as the first stable version? The alternative is separate
      version numbers for the plugin and the extension.
- [ ] Decide: betas only from tags, or also from every push to a `beta` branch?

## Who may publish

The publishing jobs (`jetbrains`, `marketplace`, `openvsx`, and `release`, which puts the files on GitHub) run in the GitHub environment `release`. As it comes, an environment asks for
nothing, and any pushed version tag publishes. To have a person approve each release:

- [ ] Settings → Environments → `release` → Required reviewers: yourself; and, if wanted, "Deployment
      branches and tags" limited to tags `v*`.
- [ ] Settings → Rules → Rulesets → a tag ruleset for `v*` that only you may create, update or delete: a
      version tag is what starts a release, on whatever commit it is put.
- [ ] Decide: pin the actions of `publish.yml` by commit (`actions/checkout@<sha>`) and install `vsce` and
      `ovsx` from a lock file. As it is, they are named by version, and what those versions depend on is
      resolved when the release runs, in jobs that hold the tokens.
- [ ] The secrets (`PUBLISH_TOKEN`, the signing ones, `OVSX_TOKEN`) can then be secrets of that
      environment instead of the repository, so that no other workflow can read them.

## Before a tag is pushed

The workflow runs the tests of `tests.yml` (the extension in a real Visual Studio Code among them) and
`verifyPlugin`, and nothing that needs a real JetBrains IDE: RustRover and CLion need a licence where they
run. So, on a machine that has one:

- [ ] `e2e/docker/run.sh all` passes (the real IDEs with the plugin installed, the extension in a real
      editor);
- [ ] New Task and Edit Task were opened once in an IDE: the Interactor choice and its command field show
      as they should (no test opens these dialogs);
- [ ] one submission was made through the plugin with a submitter that asks for its login here.

## If a release fails half way

The GitHub release is made from the built files whatever the stores did, and the workflow can be run again
for the same tag (Actions → the run → Re-run failed jobs): the release is kept and its files replaced, the
Visual Studio Marketplace and Open VSX are asked with `--skip-duplicate` and pass over a version they have. JetBrains
Marketplace does not take one version twice: if that upload went through and something after it failed,
re-run only the jobs that failed.

## Trying it

- A beta first: `git tag v5.1.0 && git push origin v5.1.0`.
- Locally, without publishing: `./gradlew buildPlugin -PchelperVersion=5.1.0` and, in `vscode/`,
  `npx @vscode/vsce package --no-dependencies --pre-release`.

## Sources

- <https://plugins.jetbrains.com/docs/intellij/publishing-plugin.html>
- <https://plugins.jetbrains.com/docs/intellij/plugin-signing.html>
- <https://code.visualstudio.com/api/working-with-extensions/publishing-extension>
- <https://devblogs.microsoft.com/devops/retirement-of-global-personal-access-tokens-in-azure-devops>
- <https://github.com/eclipse/openvsx/wiki/Publishing-Extensions>
