# Release the ground station

For the people who make the releases. GitHub builds the installers that are published. An installer built on your own computer is only for testing.

## How an installer is made

`./gradlew installer` in `server/` does everything:

1. It compiles the server into a jar, with the version from `proto/version.properties`.
2. It collects that jar, the libraries, the web interface from `web/dist` and, on Linux, the menu entry and the service in `build/installer-files`.
3. `jpackage`, a tool of the JDK, adds Java and a start program and writes the installer to `build/installer`.

It makes only the installer of the system and processor it runs on: `.deb`, `.exe` or `.dmg`. It does not build the web interface, but takes what is in `web/dist`. Icons, install scripts and tests are in `server/packaging`.

## Try it on your computer

Do this after changing the build, `server/packaging`, or where the server keeps its files. On Debian or Ubuntu, in `server/`:

```bash
./gradlew installer
sudo apt install --reinstall ./build/installer/USSOI-server-*.deb
XDG_DATA_HOME=$(mktemp -d) packaging/smoke-test.sh /opt/ussoi/bin/ussoi
```

The last line must end with `OK`. It uses an empty data folder, so your own data is not touched. `packaging/linux/service-test.sh` tests the service, but needs a computer where it never ran, so leave that to GitHub.

## Make a release

The examples use version 3.0.1.

1. **Choose the version.** The rules are under "Versions" in [the contract](../../proto/README.md). All parts share one number.
2. **Set it** as `release` in `proto/version.properties`, and in `web/`:
   ```bash
   npm version 3.0.1 --no-git-tag-version
   ```
3. **Build the web interface and run its tests**, in `web/`:
   ```bash
   npm ci
   npm test
   npm run build
   ```
4. **Test the server** with `./gradlew test` in `server/`.
5. **Commit** the version and `web/dist` together, and push to `main`.
6. **Try all systems.** On GitHub open **Actions > Ground station installers > Run workflow**. It builds, installs and starts every installer, and publishes nothing. Continue only when all are green.
7. **Tag the same commit:**
   ```bash
   git tag server-3.0.1
   git push origin server-3.0.1
   ```
   GitHub builds and tests again and makes a draft release. It stops if the tag and `proto/version.properties` differ.
8. **Check the draft** on the Releases page. It must have five files: two `.deb` (`x64` and `arm64`), one `.exe` and two `.dmg`. Install one over the version before, and check that the accounts and rooms are still there. Write what changed.
9. **Publish it.** Release the server before the phone app, because servers are updated first.
10. **Update the website:** on GitHub open **Actions > Documentation > Run workflow**.
11. **After server and app are both published**, run `npm run proto:accept` in `web/` and commit the result. Later changes of the messages are then compared with this release.

## If something goes wrong

- **The build of a tag fails:** there is no draft. Fix it on `main`, delete the tag with `git push --delete origin server-3.0.1` and `git tag -d server-3.0.1`, and go on from step 6.
- **The draft is wrong:** delete the draft and the tag, then do the same.
- **The release is already public:** never replace its files or move its tag. Make a new patch version.
