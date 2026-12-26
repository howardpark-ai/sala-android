package ai.salamander.app.core

import java.io.File
import java.nio.file.Files

/**
 * Runs [block] with a temporary folder that is removed afterwards, pass or fail. The build points java.io.tmpdir inside its own build folder
 * (app/build.gradle.kts), so a test run that is killed leaves nothing outside what scripts/build.sh locks and removes.
 */
fun <T> withTempFolder(block: (File) -> T): T {
    val folder = Files.createTempDirectory("sala-android.").toFile()
    try {
        return block(folder)
    } finally {
        check(folder.deleteRecursively()) { "left behind: $folder" }
    }
}
