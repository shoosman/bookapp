package com.shoosman.bookapp.ui.book

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shoosman.bookapp.App
import com.shoosman.bookapp.data.*
import com.shoosman.bookapp.ui.common.Cover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CycleEditor(book: BookEntity, index: SeriesIndex, dismiss: () -> Unit) {
    val current = index[book]
    val display = index.display(book)
    var selected by remember(book.id) { mutableStateOf(current?.key) }
    var name by remember(book.id) { mutableStateOf(display.series) }
    var ordinal by remember(book.id) { mutableStateOf(if (display.seriesIndex > 0) SeriesGuess.format(display.seriesIndex) else "") }
    var filter by remember(book.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val number = ordinal.replace(',', '.').toFloatOrNull()
    val valid = ordinal.isBlank() || (number != null && number.isFinite() && number > 0)
    val choices = remember(index, book.author, filter) {
        val author = authorKey(book.author)
        index.cycles.filter { BookSearch.matches(filter, it.name, it.author) }
            .sortedWith(compareBy({ authorKey(it.author) != author }, { it.name.lowercase() }))
    }
    val target = index.cycles.find { it.key == selected }
        ?: index.cycles.find { BookSearch.normalize(it.name) == BookSearch.normalize(name) && authorKey(it.author) == authorKey(book.author) }
    val conflict = target?.books?.firstOrNull { it.id != book.id && number != null && it.seriesIndex == number }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(if (current == null) "Добавить в цикл" else "Изменить цикл") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(name, { name = it; selected = null; remove = false }, label = { Text("Название цикла") },
                            singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(ordinal, { ordinal = it }, label = { Text("Том") }, isError = !valid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true, modifier = Modifier.width(78.dp))
                    }
                    if (current != null) {
                        TextButton(onClick = { remove = !remove }) {
                            Text(if (remove) "Отменить исключение" else "Убрать из цикла")
                        }
                    }
                    if (!valid) Text("Укажи положительный номер или оставь поле пустым.", color = MaterialTheme.colorScheme.error)
                    if (conflict != null) Text("Этот номер уже занят книгой «${conflict.title}». Обе записи сохранятся.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    if (error) Text("Не удалось сохранить цикл", color = MaterialTheme.colorScheme.error)
                    if (index.cycles.isNotEmpty()) OutlinedTextField(filter, { filter = it }, singleLine = true,
                        label = { Text("Поиск по циклам и авторам") }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                }
                items(choices, key = { it.key }) { cycle ->
                    val active = cycle.key == target?.key
                    Surface(shape = MaterialTheme.shapes.medium, color = if (active) MaterialTheme.colorScheme.primaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent) {
                        Column(Modifier.fillMaxWidth().clickable { selected = cycle.key; name = cycle.name; remove = false }.padding(12.dp)) {
                            Text(cycle.name, style = MaterialTheme.typography.titleSmall)
                            Text(listOf(cycle.author, "Томов — ${cycle.rows.size}").filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (remove || BookSearch.normalize(name).isNotBlank() && valid), onClick = {
                busy = true
                scope.launch {
                    try {
                        if (remove) App.instance.repo.detachSeries(book.id)
                        else App.instance.repo.assignSeries(book.id, name, number ?: 0f, target)
                        dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (remove) "Исключить" else "Сохранить") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun EditionsDialog(copies: List<BookEntity>, dismiss: () -> Unit, open: (Long) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Версии книги") },
        text = {
            LazyColumn {
                items(copies, key = { it.id }) { book ->
                    Row(Modifier.fillMaxWidth().clickable { dismiss(); open(book.id) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Cover(book.title, book.author, book.coverPath, Modifier.size(42.dp, 60.dp))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(book.title, style = MaterialTheme.typography.titleSmall)
                            val formats = listOfNotNull(
                                if (book.hasText) book.textFormat?.uppercase() ?: "Текст" else null,
                                if (book.hasAudio) "Аудио" else null
                            ).joinToString(" + ").ifEmpty { "Без файлов" }
                            Text(formats, color = MaterialTheme.colorScheme.primary)
                            Text(BookStatus.label(book.status) + " · ${(book.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text("Закрыть") } })
}
