# Public catalog probe: offline checks

From the project root, run `./gradlew :app:testDebugUnitTest --tests 'com.lizercool.radar.PublicProbeTest'`.
The seven test methods exercise fixed task schemas, permissions, lease windows, numeric IP parsing, the mixed-DNS policy, address pinning, parsing of the owner's TXT, and a HEAD reply without following redirects or reading its body. Fixtures are byte arrays; no public host is contacted.

During preparation, a separate JVM smoke run also compiled Probe.java, PublicTask.java and PublicProbeTest.java with javac --release 17 and the API 36 android.jar, then ran JUnitCore with Android 10 framework classes. These tests do not establish live device behavior for Doze, DNS, TLS or connectivity handover: use an enrolled, consenting staging domain and real Android for acceptance.
