- The Kotlin Toolchain builds and publishes the artifacts. The coordinates are unchanged. An AAR
  holds its classes in `libs/<module>-jvm.jar`, a root artifact has `pom` packaging and no javadoc
  jar, and `kotlin-stdlib` is a runtime dependency in every POM.
- The API reference is one Dokka site per module under an index page, so its page URLs change.
- Snapshots are published on request, not on every push to `main`, and are named
  `<last release>.<commits since>-g<sha>-SNAPSHOT`. `<next patch>-SNAPSHOT` is no longer updated, and
  a snapshot has no BOM.
- `sdk-bom` is uploaded by hand after the modules, so it reaches Maven Central later than they do.
