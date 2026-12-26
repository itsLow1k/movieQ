package ru.movieq.tv.ui.main

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import ru.movieq.tv.ui.common.TvScreenButton
import ru.movieq.tv.ui.common.TvScreenHeader
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.common.tvScreen
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvPanel

private data class HelpTopic(val title: String, val paragraphs: List<String>)

private val helpTopics = listOf(
    HelpTopic("Как начать", listOf(
        "1. Над строкой поиска откройте «Источник поиска». Выберите RuTracker, Rutor, JacRed или HDRezka стрелками ↑ и ↓ и нажмите OK.",
        "2. Если нужно войти или сменить адрес, откройте «Настройки → Источник поиска». Строка «Настраиваемый источник» выбирает, чьи параметры показаны. Источник для поиска выбирается на главном экране.",
        "3. Введите название и нажмите «Искать». Откройте результат кнопкой OK. Для HDRezka запустите видео кнопкой «Смотреть». Для раздачи выберите «Открыть в TorrServe».",
        "В справке ↑ и ↓ выбирают тему. Нажмите → или OK для перехода к тексту, ↑ и ↓ для прокрутки и ← для возврата к темам."
    )),
    HelpTopic("Поиск и результаты", listOf(
        "Введите название с экранной клавиатуры или выберите микрофон. Разрешение на микрофон нужно для голосового ввода.",
        "В выдаче раздач можно изменить сортировку и применить фильтры. Доступные варианты зависят от результатов. «Показать ещё» открывает следующую часть уже найденного списка.",
        "Чтобы снова открыть выдачу текущего источника, нажмите «Вернуться к результатам» в верхнем левом углу главного экрана.",
        "В «Настройки → Поиск и история» можно настроить сортировку, количество результатов, постеры раздач и сохранение запросов. «Глубина поиска» для RuTracker и Rutor находится в настройках источника."
    )),
    HelpTopic("RuTracker", listOf(
        "На главном экране нажмите «Войти в RuTracker» или откройте «Настройки → Источник поиска → Авторизация на RuTracker». В форме можно сохранить логин и пароль. Нажмите «Войти на сайте», чтобы продолжить вручную или воспользоваться кнопкой «Заполнить и войти».",
        "Если сайт просит пройти капчу или Cloudflare, завершите проверку во встроенном окне. При поиске нажмите «Готово — показать результаты». На странице сайта удерживайте OK, чтобы переключить курсор, или нажмите MENU, чтобы перейти к панели управления.",
        "Чтобы сменить домен, откройте «Настройки → Источник поиска → Домен RuTracker». Выберите адрес из списка или нажмите «Добавить домен». У каждого домена своя сессия, поэтому после смены сайт может снова попросить войти."
    )),
    HelpTopic("Rutor", listOf(
        "Выберите Rutor над строкой поиска. Поиск работает без аккаунта.",
        "Если сайт недоступен, выберите Rutor в строке «Настраиваемый источник». Откройте «Зеркала Rutor», проверьте доступность и выберите или добавьте зеркало.",
        "Откройте раздачу через «Открыть в TorrServe». В автоматическом режиме movieQ пробует файл .torrent, затем ссылку magnet, если она доступна."
    )),
    HelpTopic("JacRed", listOf(
        "Выберите JacRed в строке «Настраиваемый источник», затем откройте «Серверы JacRed». Выберите адрес или нажмите «Добавить сервер». Введите базовый адрес без /api и ключ поиска, если он требуется.",
        "API-ключ привязан к адресу сервера. При ошибке 401 или 403 проверьте ключ и права доступа у владельца сервера.",
        "Панель «Трекеры» показывает список для выделенного сервера. Если сервер отвечает, а выдача пуста, уточните запрос или проверьте состояние индекса у владельца.",
        "Новые раздачи JacRed открываются по magnet. Если в настройках RuTracker или Rutor выбран общий режим «Только файл .torrent», переключите его на автоматический или «Только magnet»."
    )),
    HelpTopic("HDRezka", listOf(
        "Чтобы проверить или сменить зеркало, выберите HDRezka в строке «Настраиваемый источник» и откройте «Домены HDRezka».",
        "Если сайт требует вход, нажмите «Войти в HDRezka» на главной или откройте «Авторизация на HDRezka» в настройках источника. Введите email и пароль и нажмите «Войти».",
        "Если сайт просит пройти проверку в браузере или вход не удался, выберите «Открыть сайт для входа». Кнопка «Заполнить и войти» использует сохранённые данные. Если сайт перенаправил вас на другое зеркало, проверьте адрес перед отправкой пароля. По завершении выберите «Готово — проверить вход»."
    )),
    HelpTopic("Плеер HDRezka", listOf(
        "Откройте плитку фильма или сериала. Для сериала выберите сезон и серию. Подтвердите озвучку и качество, затем нажмите «Смотреть». Если есть сохранённая позиция, можно продолжить или запустить видео с начала.",
        "Во время просмотра ← и → перематывают на 10 секунд. OK открывает шкалу времени. На шкале стрелки выбирают позицию, OK выполняет переход, а «Назад» отменяет его. Если позиция не выбрана, OK переключает паузу.",
        "Нажмите ↑ со шкалы, чтобы перейти к кнопкам воспроизведения и переключения серий. Нажмите ↓ или MENU для выбора озвучки, качества, скорости и доступных дорожек или субтитров.",
        "«Назад» сначала закрывает открытые элементы управления. Для выхода из плеера нажмите «Назад» ещё раз после подсказки. Подтверждение можно отключить в настройках плеера."
    )),
    HelpTopic("Проверка доступа", listOf(
        "Над полем поиска показаны статусы выбранного источника и адреса TorrServer из настроек.",
        "Для повторной проверки откройте список доменов или серверов источника и нажмите «Проверить доступность». Результаты показаны рядом с адресами.",
        "Если RuTracker открыл страницу входа, домен доступен. Для поиска войдите на этом домене.",
        "В «Настройки → Сеть» выберите «Режим прокси → HTTP-прокси приложения», затем задайте адрес и данные входа, если нужны. TorrServe использует настройки сети Android."
    )),
    HelpTopic("TorrServer", listOf(
        "Для раздач используется TorrServe. Если сервер не отвечает, нажмите кнопку рядом со статусом над полем поиска или откройте «Настройки → TorrServer → Открыть или установить TorrServer».",
        "Если TorrServe ещё не установлен, нажмите «Скачать и установить». Подтвердите установку и, если Android попросит, разрешите установку из movieQ.",
        "Для внешнего сервера укажите «Настройки → TorrServer → Адрес сервера». После сохранения movieQ проверит адрес автоматически.",
        "В карточке раздачи нажмите «Открыть в TorrServe». Если TorrServe предложит список файлов, выберите видео. При медленной подготовке раздачи можно увеличить «Время ожидания открытия» в настройках TorrServer."
    )),
    HelpTopic("Библиотека", listOf(
        "В карточке кнопки «Смотрю» и «Избранное» меняют отметки сразу. Через «В библиотеку» можно выбрать статус «Просмотрено», изменить папку или снять отметки.",
        "В «Библиотеке» можно выбрать категорию, папку, жанр и порядок сортировки. OK на записи открывает карточку. Чтобы убрать запись из библиотеки movieQ, выберите «Удалить» и подтвердите действие.",
        "В ленте «Продолжить просмотр» на главной выбирайте запись стрелками ← и →. Для HDRezka сохраняются серия и позиция. Раздачи RuTracker, Rutor и JacRed снова открываются через TorrServe. Позиция зависит от внешнего плеера.",
        "Чтобы найти другой вариант, выберите «Искать в другом источнике» в карточке. Поиск начнётся сразу по исходному запросу или по названию, если запрос не сохранился.",
        "Лимит недавних открытий и их показ на главной настраиваются в «Настройки → Поиск и история». Избранное хранится независимо от лимита."
    )),
    HelpTopic("Обновления movieQ", listOf(
        "movieQ проверяет новые выпуски на GitHub при запуске. Чтобы проверить вручную, откройте «Настройки → Дополнительно → Проверить обновления на GitHub».",
        "Если появился новый выпуск, нажмите «Скачать», затем «Установить». Подтвердите обновление в системном установщике Android. «Пропустить эту версию» скрывает автоматическое предложение этого выпуска."
    )),
    HelpTopic("Данные и очистка", listOf(
        "Настройки, сессии сайтов, история, библиотека и журналы ошибок хранятся на устройстве. Путь к журналам указан в «Настройки → Дополнительно → Где найти журналы ошибок».",
        "Запрос получает выбранный источник. JacRed также получает ключ своего сервера, а TorrServe — файл .torrent или magnet. Если включены постеры, поставщик получает название для поиска обложки. Служба голосового ввода Android может обрабатывать звук на своих серверах.",
        "Чтобы удалить историю запросов, откройте «Настройки → Поиск и история → Очистить историю запросов». Записи библиотеки сохранятся.",
        "Чтобы удалить все локальные данные movieQ, откройте в Android «Приложения → movieQ → Хранилище → Очистить данные». Библиотека TorrServe хранится отдельно.",
        "Открывайте материалы, на использование которых у вас есть разрешение."
    )),
    HelpTopic("Совместимость", listOf(
        "movieQ можно установить с Android 6.0. На Android 11 с WebView 139 мы проверили поиск в RuTracker и HDRezka с сохранённым входом и просмотр фильма в HDRezka.",
        "Если проверка RuTracker не появляется, откройте в настройках телевизора список системных приложений. Найдите Android System WebView. На версиях 44 и 53 скрипт Cloudflare блокируется. Если доступно обновление WebView, установите его и перезапустите movieQ.",
        "Если видите индикатор Cloudflare или флажок, проверка уже запустилась. Дождитесь формы входа или выполните действие на странице.",
        "При ошибке сертификата проверьте дату, время и обновления системы. На Android 6.0 все четыре проверенных адреса HDRezka вернули ошибку сертификата. Если зеркало просит войти, откройте «Войти в HDRezka».",
        "На Android 6, 7, 11 и 16 плеер воспроизвёл тестовое видео H.264 720p. Если фильм не запускается, попробуйте другое качество. Для раздач нужны TorrServer и внешний плеер."
    ))
)

@Composable
internal fun AtvHelpDialog(selectedTopic: Int, onSelectTopic: (Int) -> Unit, onDismiss: () -> Unit) {
    val topics = remember { helpTopics.map { FocusRequester() } }
    val answerFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val scrollStates = remember { helpTopics.map { ScrollState(0) } }
    val topicScroll = remember { ScrollState(0) }
    val scope = rememberCoroutineScope()
    val scrollStep = with(LocalDensity.current) { 120.dp.roundToPx() }
    var readingFocused by remember { mutableStateOf(false) }
    val topic = helpTopics[selectedTopic]
    val scroll = scrollStates[selectedTopic]

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.tvScreen(), verticalArrangement = Arrangement.spacedBy(TvLayout.screenGap)) {
            TvScreenHeader("Справка", "Закрыть", Modifier.focusRequester(closeFocus)
                .focusProperties { down = topics[selectedTopic]; left = topics[selectedTopic] }, onClose = onDismiss)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(TvLayout.columnGap)) {
                Column(Modifier.width(TvLayout.navigationWidth).fillMaxHeight().verticalScroll(topicScroll),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    helpTopics.forEachIndexed { index, item ->
                        TvScreenButton(item.title, Modifier.fillMaxWidth().height(TvLayout.navigationRowHeight).focusRequester(topics[index])
                            .onFocusChanged { if (it.isFocused) onSelectTopic(index) }
                            .focusProperties {
                                up = if (index == 0) closeFocus else topics[index - 1]
                                down = if (index == topics.lastIndex) topics[index] else topics[index + 1]
                                right = answerFocus
                            }, sectionSelected = selectedTopic == index) {
                            onSelectTopic(index)
                            answerFocus.requestFocus()
                        }
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight().focusRequester(answerFocus)
                    .onFocusChanged { readingFocused = it.isFocused }
                    .tvPanel(focused = readingFocused)
                    .onPreviewKeyEvent {
                        when (it.key) {
                            Key.DirectionLeft -> {
                                if (it.type == KeyEventType.KeyDown) topics[selectedTopic].requestFocus()
                                true
                            }
                            Key.DirectionUp, Key.DirectionDown -> {
                                if (it.type == KeyEventType.KeyDown) {
                                    if (it.key == Key.DirectionUp && scroll.value == 0) closeFocus.requestFocus()
                                    else {
                                        val delta = if (it.key == Key.DirectionDown) scrollStep else -scrollStep
                                        scope.launch { scroll.animateScrollTo((scroll.value + delta).coerceIn(0, scroll.maxValue)) }
                                    }
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable().padding(horizontal = TvLayout.panelPadding, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvScreenLabel(topic.title, 26, Color(AppColors.TEXT_PRIMARY), weight = FontWeight.SemiBold)
                    Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        topic.paragraphs.forEach { TvScreenLabel(it, 17, Color(AppColors.TEXT_SECONDARY)) }
                    }
                    Spacer(Modifier.fillMaxWidth().height(1.dp).background(TvScreenColors.divider))
                    val hint = when {
                        !readingFocused -> "→ Читать"
                        scroll.maxValue in 1 until Int.MAX_VALUE -> "↑↓ Прокрутка · ← К темам"
                        else -> "← К темам"
                    }
                    TvScreenLabel(hint, 15, TvScreenColors.accent)
                }
            }
        }
        LaunchedEffect(Unit) { topics[selectedTopic].requestFocus() }
    }
}
