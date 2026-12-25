# Third-Party Notices

Openmi Android is distributed under the GNU General Public License v3.0 (see [LICENSE](LICENSE)).

This project includes or derives from the following third-party software:

## Termux terminal modules

- **Components:** `terminal-emulator/` and `terminal-view/`
- **Origin:** [termux/termux-app](https://github.com/termux/termux-app)
- **License:** GNU General Public License v3.0 (GPLv3)
- **Notes:** These modules provide the terminal emulation and terminal view used by the embedded Termux runtime. They are distributed under the same GPLv3 terms as the rest of this repository. The full license text is available in [LICENSE](LICENSE).

## Termux bootstrap & packages

- **Components:** Native Termux bootstrap archives and packages downloaded/installed at runtime
- **Origin:** [termux/termux-packages](https://github.com/termux/termux-packages)
- **License:** Individual packages are distributed under their respective open-source licenses (predominantly GPL-compatible licenses). Source code is available from the Termux project and the respective upstream projects.

## AndroidX, Kotlin, and other dependencies

Libraries declared in `app/build.gradle.kts`, `terminal-emulator/build.gradle.kts`, `terminal-view/build.gradle.kts`, and the Gradle build files are distributed under their respective licenses (Apache-2.0, MIT, BSD, or GPL-compatible terms). Refer to each dependency's published license for details.
