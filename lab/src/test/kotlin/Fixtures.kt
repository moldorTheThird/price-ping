import org.junit.Assume.assumeTrue
import java.io.File

/**
 * Saved store pages used by the golden tests live in `lab/fixtures`, which is NOT part of the repository: they are the stores' content,
 * and a page captured from a real browser carries the location, IP address and session ids of whoever captured it.
 * A test that needs one is skipped when it is not there (see CONTRIBUTING.md for how to capture your own).
 */
fun fixture(name: String): File {
    val f = File("fixtures/$name")
    assumeTrue("saved store page not in this checkout: $name", f.exists())
    return f
}

fun fixtureFiles(match: (File) -> Boolean): Array<File> {
    val found = File("fixtures").listFiles { f -> match(f) }.orEmpty()
    assumeTrue("saved store pages not in this checkout", found.isNotEmpty())
    return found.sortedBy { it.name }.toTypedArray()
}
