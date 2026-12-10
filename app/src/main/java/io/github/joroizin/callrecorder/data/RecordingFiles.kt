package io.github.joroizin.callrecorder.data

/** Atomically reserves the first available name, without listing any directory. */
internal fun reserveRecordingName(base: String, reserve: (String) -> Boolean): String {
    var name = "$base.m4a"
    var suffix = 2
    while (!reserve(name)) name = "${base}_${suffix++}.m4a"
    return name
}

/** Exact stored references take precedence; look by name only for older, plain-name rows. */
internal fun <T : Any> locateRecording(
    reference: String,
    privateFile: (String) -> T?,
    document: (String) -> T,
    chosenTree: String?,
    pastTrees: Set<String>,
    findInTree: (tree: String, name: String) -> T?,
): T? {
    // An inaccessible URI must not resolve to a different recording with the same name.
    if (reference.startsWith("content://")) return document(reference)
    privateFile(reference)?.let { return it }
    for (tree in (listOfNotNull(chosenTree) + pastTrees).distinct()) {
        findInTree(tree, reference)?.let { return it }
    }
    return null
}
