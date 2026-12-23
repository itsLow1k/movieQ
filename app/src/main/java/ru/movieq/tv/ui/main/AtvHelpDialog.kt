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
        "1. Над полем поиска нажмите кнопку с названием источника, например «Источник поиска: RuTracker». Выберите источник стрелками вверх и вниз и нажмите OK.",
        "2. В настройках выберите источник кнопкой над разделом «Источник поиска». Здесь можно войти на RuTracker, выбрать сервер JacRed или домен HDRezka. Выбор для поиска остаётся на главном экране.",
        "3. Введите название и нажмите «Искать». Выберите раздачу, нажмите OK, затем «Открыть в TorrServe» и выберите файл. Установить TorrServe можно из приложения."
    )),
    HelpTopic("Поиск и результаты", listOf(
        "Введите название с экранной клавиатуры или выберите микрофон. Разрешение на микрофон нужно для голосового ввода.",
        "В результатах можно изменить сортировку, выбрать озвучку и применить фильтры. Доступные фильтры зависят от полученных раздач. «Показать ещё» раскрывает следующую часть уже найденного списка.",
        "Чтобы снова открыть выдачу, нажмите «Вернуться к результатам» в верхнем левом углу главного экрана.",
        "Начальную сортировку и размер порции раздач можно задать в «Настройки → Поиск и история». Глубина поиска RuTracker задаётся в настройках источника."
    )),
    HelpTopic("RuTracker", listOf(
        "На главном экране нажмите «Войти в RuTracker» или откройте «Настройки → Источник поиска → Авторизация на RuTracker». В форме можно сохранить логин и пароль. Нажмите «Войти на сайте», чтобы продолжить вручную или воспользоваться кнопкой «Заполнить и войти».",
        "Если сайт просит пройти капчу или Cloudflare, завершите проверку во встроенном окне. При поиске нажмите «Готово — показать результаты». На странице сайта удерживайте OK, чтобы переключить курсор, или нажмите MENU, чтобы перейти к панели управления.",
        "Чтобы сменить домен, откройте «Настройки → Источник поиска → Домен RuTracker». Выберите адрес из списка или нажмите «Добавить домен». У каждого домена своя сессия, поэтому после смены сайт может снова попросить войти."
    )),
    HelpTopic("JacRed", listOf(
        "Выберите JacRed в строке «Настраиваемый источник», затем откройте «Серверы JacRed». Выберите адрес или нажмите «Добавить сервер». Введите базовый адрес без /api и ключ поиска, если он требуется.",
        "API-ключ привязан к адресу сервера. При ошибке 401 или 403 проверьте ключ и права доступа у владельца сервера.",
        "Панель «Трекеры» показывает список для сервера, на котором стоит фокус. Если поиск работает, но выдача пуста, уточните запрос или проверьте состояние индекса у владельца."
    )),
    HelpTopic("HDRezka", listOf(
        "Чтобы сменить домен, выберите HDRezka в строке «Настраиваемый источник» и откройте «Домены HDRezka».",
        "Откройте плитку фильма или сериала. У сериала сезоны и серии находятся рядом с вкладками озвучки и качества. Выберите серию и нажмите «Смотреть». Запись сериала в истории снова открывает выбор серий."
    )),
    HelpTopic("Проверка доступа", listOf(
        "Над полем поиска показаны статусы выбранного источника и адреса TorrServer из настроек.",
        "Для повторной проверки откройте список доменов или серверов источника и нажмите «Проверить доступность». Результаты показаны рядом с адресами.",
        "Если RuTracker открыл страницу входа, домен доступен. Для поиска войдите на этом домене.",
        "HTTP-прокси для поиска задаётся в «Настройки → Сеть». Там же можно указать логин и пароль прокси."
    )),
    HelpTopic("TorrServer", listOf(
        "Если сервер не отвечает, нажмите его статус над полем поиска или выберите «Настройки → TorrServer → Открыть или установить TorrServer».",
        "Если TorrServe отсутствует, нажмите «Скачать и установить». Скачается последний стабильный Android-релиз TorrServe MatriX. Подтвердите установку и, если Android попросит, разрешите установку из movieQ.",
        "Открытие TorrServe или раздачи может запустить локальный сервер. Статус обновляется при запуске movieQ и после возврата из TorrServe.",
        "Для внешнего TorrServer задайте его адрес в «Воспроизведении». После сохранения приложение проверит адрес автоматически."
    )),
    HelpTopic("Библиотека", listOf(
        "OK открывает карточку. Для повторного поиска нажмите «Искать в другом источнике» и выберите источник. Поиск начнётся сразу по исходному запросу. Если он не сохранился, приложение возьмёт название из карточки. Назад возвращает к предыдущему экрану.",
        "Удерживайте OK или нажмите MENU на результате поиска, чтобы изменить отметку избранного. В карточке выберите «В библиотеку», чтобы отметить просмотр или добавить запись в папку. Для раздачи можно выбрать «Открыть с отметкой».",
        "В «Продолжить просмотр» на главной выбирайте запись стрелками влево и вправо. HDRezka запоминает серию и позицию. Для RuTracker и JacRed снова откроется раздача в TorrServe. Продолжение с того же места зависит от внешнего плеера.",
        "Если для записи уже сохранён .torrent или magnet, её можно открыть без повторного поиска. Для просмотра нужны доступный сервер и источники раздачи.",
        "Удалить одну запись можно кнопкой «Удалить» в библиотеке. Лимит недавних открытий и их показ на главном экране настраиваются в «Настройки → Поиск и история». Избранное хранится независимо от лимита.",
        "Чтобы удалить только поисковые запросы, выберите «Очистить историю запросов» в том же разделе."
    )),
    HelpTopic("Данные и очистка", listOf(
        "Настройки, сессия RuTracker, история, избранное и журналы ошибок хранятся на устройстве. Путь к журналам указан в «Настройки → Дополнительно → Где найти журналы ошибок».",
        "Запрос получает выбранный источник поиска. JacRed также получает ключ своего сервера, а TorrServe — выбранный .torrent или magnet. Если включены постеры, их поставщик получает название для поиска обложки. Служба голосового ввода Android может обрабатывать звук на своих серверах.",
        "Чтобы удалить все локальные данные movieQ, откройте в Android «Приложения → movieQ → Хранилище → Очистить данные». Библиотека TorrServe хранится отдельно.",
        "Открывайте материалы, на использование которых у вас есть разрешение."
    ))
)

@Composable
internal fun AtvHelpDialog(selectedTopic: Int, onSelectTopic: (Int) -> Unit, onDismiss: () -> Unit) {
    val topics = remember { helpTopics.map { FocusRequester() } }
    val answerFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val scrollStates = helpTopics.map { remember(it.title) { ScrollState(0) } }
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
