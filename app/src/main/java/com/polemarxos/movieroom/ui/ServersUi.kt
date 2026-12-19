package com.polemarxos.movieroom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polemarxos.movieroom.Settings
import com.polemarxos.movieroom.core.Servers
import com.polemarxos.movieroom.core.SignalServer

/** Result of a server test: null = still testing, "" = works, otherwise why not. */
class ServerTest {
    var url by mutableStateOf("")
    var result by mutableStateOf<String?>(null)
}

/**
 * Signalling servers, like the Windows app's Servers window: choose the one in use, add / edit / remove / test, and
 * export or import the list as a file (to give friends your own server).
 */
@Composable
fun ServersSection(s: Settings, a: SettingsActions, startEditing: SignalServer? = null) {
    var editing by remember { mutableStateOf(startEditing) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<SignalServer?>(null) }
    Text("Rooms find each other through a signalling server (ntfy), end-to-end encrypted. Everyone in a room must use the same server.",
        style = MaterialTheme.typography.bodySmall, color = C.Muted)
    Spacer(Modifier.height(8.dp))
    for (srv in s.servers) {
        val chosen = Servers.same(srv.url, s.signalServer)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                .background(if (chosen) C.Red.copy(alpha = 0.12f) else C.Surface)
                .clickable { a.change(s.copy(signalServer = srv.url)) }.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(chosen, { a.change(s.copy(signalServer = srv.url)) })
            Column(Modifier.weight(1f)) {
                Text(srv.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(srv.url, style = MaterialTheme.typography.bodySmall, color = C.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { editing = srv }) { Icon(Icons.Default.Edit, "Edit", tint = C.Muted) }
            IconButton(onClick = { removing = srv }, enabled = s.servers.size > 1) { Icon(Icons.Default.Delete, "Remove", tint = C.Muted) }
        }
    }
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { adding = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(4.dp)); Text("Add") }
        TextButton(onClick = a::importServers) { Text("Import") }
        TextButton(onClick = a::exportServers) { Text("Export") }
    }
    if (adding || editing != null) {
        val old = editing
        ServerDialog(old, s.servers, a, onDismiss = { adding = false; editing = null }) { name, url ->
            val list = s.servers.toMutableList()
            if (old != null) {
                val i = list.indexOf(old)
                if (i >= 0) list[i] = SignalServer(name, url)
            } else list.add(SignalServer(name, url))
            // editing the server in use keeps it in use; a new server is chosen right away
            val chosen = if (old == null || Servers.same(old.url, s.signalServer)) url else s.signalServer
            val (fixed, cur) = Servers.ensure(list, chosen)
            a.change(s.copy(servers = fixed, signalServer = cur))
            adding = false; editing = null
        }
    }
    removing?.let { r ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${r.name}?") },
            text = { Text(r.url) },
            confirmButton = {
                TextButton(onClick = {
                    val (fixed, cur) = Servers.ensure(s.servers - r, if (Servers.same(r.url, s.signalServer)) null else s.signalServer)
                    a.change(s.copy(servers = fixed, signalServer = cur))
                    removing = null
                }) { Text("Remove", color = C.Red) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ServerDialog(old: SignalServer?, all: List<SignalServer>, a: SettingsActions, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf(old?.name ?: "") }
    var url by remember { mutableStateOf(old?.url ?: "") }
    var error by remember { mutableStateOf("") }
    val test = remember { ServerTest() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (old == null) "Add a server" else "Edit server") },
        text = {
            Column {
                OutlinedTextField(name, { if (it.length <= 40) name = it }, label = { Text("Name") }, placeholder = { Text("My server") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(url, { url = it; error = ""; test.result = null; test.url = "" }, label = { Text("Address") },
                    placeholder = { Text("http://203.0.113.10:8085") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Text("Your own server can use http:// with its IP address and port. Typed without http://, it is added for you.",
                    style = MaterialTheme.typography.bodySmall, color = C.Muted, modifier = Modifier.padding(top = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    TextButton(onClick = {
                        val u = Servers.normalize(url)
                        if (u == null) { error = "This is not a valid address."; return@TextButton }
                        url = u
                        test.url = u
                        test.result = null
                        a.testServer(u) { r -> if (test.url == u) test.result = r ?: "" }
                    }, enabled = url.isNotBlank()) { Text("Test") }
                    when {
                        test.url != "" && test.result == null -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        test.result == "" -> Text("It works", color = C.Green, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                test.result?.takeIf { it.isNotEmpty() }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val u = Servers.normalize(url)
                when {
                    u == null -> error = "This is not a valid address."
                    all.any { it != old && Servers.same(it.url, u) } -> error = "This server is already in the list."
                    else -> onSave(name.trim().ifBlank { Servers.hostOf(u) }, u)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
