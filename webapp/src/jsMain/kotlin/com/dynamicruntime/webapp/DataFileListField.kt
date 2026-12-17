package com.dynamicruntime.webapp

import com.dynamicruntime.common.filekind.FileKind
import com.dynamicruntime.common.schema.SchType
import kotlinx.coroutines.launch
import react.FC
import react.Key
import react.Props
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.span
import react.useEffectOnce
import react.useRef
import react.useState
import web.cssom.ClassName

/**
 * A list of files uploads from its field (issue #1938): **Upload…** under the field's label, as a single file field has
 * it, with no **+ Add** first. Picking files adds an entry for each once its upload is done, so the form's values hold only
 * finished files, as a single field's do; while they upload, each shows its own progress here. The files already in the
 * list are drawn by the form, each with its ✕ (`SchemaFormLists.kt`).
 *
 * Its maximum (`maxItems`) is kept as files are picked: only what fits is uploaded, and what was not added is said
 * ([filesThatFit], [leftOutText]); at the maximum the picker is hidden and the field says "4 of 4" ([listCountText]). A
 * file uploading counts against it, since it will be an entry.
 *
 * Theme: #DFILE.
 */

/** A file picked for a list, uploading until it is an entry: told apart by [key], whatever its name. */
class ListUpload(val key: Int, val file: dynamic, val kind: FileKind)

external interface DataFileListFieldProps : Props {
    /** The list's schema; its item type says the kinds of file it takes, and how large. */
    var type: SchType
    /** The list's entries: the ids of the files it holds. */
    var elements: List<Any?>
    /** What the field is called, for the picker's name to assistive technology. */
    var label: String
    var describedBy: String?
    /** The list with a file uploaded added at its end. */
    var onEmit: (List<Any?>) -> Unit
    /** A file uploaded and added. */
    var onCommit: (() -> Unit)?
}

val DataFileListField = FC<DataFileListFieldProps> { props ->
    val item = props.type.itemType ?: return@FC
    val max = listMax(props.type)
    // A guest attaches no file (issue #1995): the reason in place of the picker. Theme: #GUEST.
    val isGuest = useShellFacts().guest != null
    val (uploads, setUploads) = useState(emptyList<ListUpload>())
    var notes by useState(emptyList<String>())
    val nextKey = useRef(0)
    // The list as it stands: what was last drawn, and what an upload finished since added to it, so two finishing
    // before the form draws again both land.
    val current = useRef(props.elements)
    current.current = props.elements
    val latest = useRef(props)
    latest.current = props
    // The uploads running, counted as they are taken rather than when the next render draws them, so a second pick
    // made before then sees the room the first already took.
    val running = useRef(0)
    // A file removed makes room, so what was said of the last pick -- a file left out for want of it -- no longer holds.
    val lastSize = useRef(props.elements.size)
    if (props.elements.size < (lastSize.current ?: 0) && notes.isNotEmpty()) notes = emptyList()
    lastSize.current = props.elements.size

    val count = props.elements.size + uploads.size

    fun finished(upload: ListUpload, fileId: String) {
        val next = (current.current ?: emptyList()) + fileId
        current.current = next
        running.current = (running.current ?: 1) - 1
        setUploads { list -> list.filter { it.key != upload.key } }
        latest.current?.onEmit?.invoke(next)
        latest.current?.onCommit?.invoke()
    }

    // An upload gone without a file makes room too, so what was said of the last pick no longer holds.
    fun dropped(upload: ListUpload) {
        running.current = (running.current ?: 1) - 1
        notes = emptyList()
        setUploads { list -> list.filter { it.key != upload.key } }
    }

    fun picked(files: List<Any>) {
        notes = emptyList()
        dataFileScope.launch {
            // Judged first, so a file this list does not take leaves its room to the next.
            val refused = mutableListOf<String>()
            val taken = mutableListOf<ListUpload>()
            for (file in files) {
                val size = (file.asDynamic().size as Number).toLong()
                val judged = judgeFile(item, file, size)
                val kind = judged.kind
                if (kind == null) {
                    val name = file.asDynamic().name as? String ?: "A file"
                    refused.add("$name: ${judged.problem ?: "This file cannot be uploaded here."}")
                } else {
                    taken.add(ListUpload(0, file.asDynamic(), kind))
                }
            }
            val holding = (current.current?.size ?: 0) + (running.current ?: 0)
            val fit = filesThatFit(taken.size, listRoom(max, holding))
            val adding = taken.take(fit.taken).map {
                val key = nextKey.current ?: 0
                nextKey.current = key + 1
                ListUpload(key, it.file, it.kind)
            }
            running.current = (running.current ?: 0) + adding.size
            setUploads { list -> list + adding }
            notes = refused + listOfNotNull(leftOutText(fit.leftOut, max))
        }
    }

    div {
        className = ClassName("data-file-field data-file-list-field")
        asDynamic()["role"] = "group"
        props.describedBy?.let { asDynamic()["aria-describedby"] = it }
        div {
            className = ClassName("data-file-actions")
            when {
                isGuest -> span { className = ClassName("type-hint"); +guestNoUploads }
                listTakesMore(max, count) -> FilePickButton {
                    label = fileListPickLabel(count)
                    accept = dataFileAccept(item)
                    busy = false
                    disabled = false
                    primary = false
                    onPickedFiles = ::picked
                }
            }
            listCountText(max, count)?.let { span { className = ClassName("type-hint list-count"); +it } }
        }
        uploads.forEach { upload ->
            ListUploadRow {
                key = upload.key.toString().unsafeCast<Key>()
                this.upload = upload
                onDone = { fileId -> finished(upload, fileId) }
                onDropped = { dropped(upload) }
            }
        }
        notes.forEach { note ->
            div {
                className = ClassName("error-text")
                +note
            }
        }
    }
}

external interface ListUploadRowProps : Props {
    var upload: ListUpload
    var onDone: (fileId: String) -> Unit
    /** The upload is gone without a file: canceled, discarded, or refused and dismissed. */
    var onDropped: () -> Unit
}

/** One file picked for a list, uploading: its name and progress, and, if it stops, what stopped it and what can be done. */
private val ListUploadRow = FC<ListUploadRowProps> { props ->
    val upload = useDataFileUpload { view -> props.onDone(view.fileId) }
    useEffectOnce { upload.start(props.upload.file, props.upload.kind, null) }
    div {
        className = ClassName("data-file-upload-row")
        span { className = ClassName("field-value"); +(props.upload.file.name as? String ?: "A file") }
        uploadProgress(upload, onCancel = props.onDropped)
        stoppedUpload(upload, onDiscard = props.onDropped)
        upload.problem?.let { problem ->
            errorText(problem)
            // Refused outright, it can never finish: nothing to resume, so it is only dismissed.
            if (upload.sent == null && upload.pending == null) {
                Button {
                    type = "link"
                    onClick = { props.onDropped() }
                    +"Dismiss"
                }
            }
        }
    }
}
