import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Чтец") {
        androidx.compose.material3.Text("Библиотека")
    }
}
