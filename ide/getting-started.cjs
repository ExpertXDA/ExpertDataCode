'use strict';

const { randomBytes } = require('node:crypto');

const revision = 2;
const seenKey = 'gettingStartedRevision';
const actions = {
    explorer: 'workbench.view.explorer', create: 'expertdata.create', import: 'expertdata.import',
    apply: 'expertdata.apply', logs: 'expertdata.logs', add: 'expertdata.addDeveloper', request: 'expertdata.request',
    shared: 'expertdata.openShared', profile: 'expertdata.profile', extensions: 'workbench.view.extensions'
};

const en = {
    title: 'Getting started', skip: 'Skip tutorial', finish: 'Start editing', back: 'Back', next: 'Next',
    progress: 'Step {step} of {total}', stepList: 'Tutorial steps',
    pages: [
        ['Get around', 'Find your files', 'Explorer opens editable copies of the current world’s datapacks in singleplayer. Use Apply Pack to publish a saved copy. Outside a local world it opens your launcher’s game folder.', [
            ['Open a file', 'In Explorer, double-click a file to keep its tab open. Right-click a file or folder to see rename, delete and other actions.'],
            ['Find a file or action', 'Ctrl+P finds files. Ctrl+Shift+F searches text. F1 opens the Command Palette, where you can search for ExpertDataCode actions.'],
            ['Return to Minecraft', 'Press Esc, use the same shortcut that opened the editor (F8 by default), or click the gray cross. Ctrl + plus/minus changes editor zoom. Ctrl+0 resets it.']
        ], [['explorer', 'Show Explorer']]],
        ['Build a pack', 'Create or import a pack', 'Work on your world’s datapacks or choose Local pack drafts for a separate datapack or resource pack.', [
            ['Start from a template', 'Run ExpertDataCode: Create Pack and select a workspace, pack type and ID.'],
            ['Bring in files', 'Import Pack ZIP accepts an archive with pack.mcmeta at its root. Import File into Pack copies a texture, model, sound or other file into a pack. Use Export Pack ZIP to share the result.'],
            ['Edit and save', 'Open .mcfunction or JSON and use the suggestions and Problems panel. Open PNG textures directly in Explorer. Save with Ctrl+S. Auto Save is off by default.']
        ], [['create', 'Create a pack'], ['import', 'Import a ZIP']]],
        ['Test in Minecraft', 'Apply, diagnose and roll back', 'Saving writes the file. Applying loads the changes in Minecraft.', [
            ['Apply changes', 'Open a pack file and press Ctrl+Alt+R or use Apply Pack. Datapacks reload on the world host. Resource packs preview in your client.'],
            ['Read errors', 'Problems can take you to the source file. Open Game Diagnostics shows reload and loader messages in Output → Minecraft.'],
            ['Recover a version', 'Restore Previous Pack rolls back to the previous applied version. Settings → expertdata.autoApply controls applying local packs after save.']
        ], [['apply', 'Choose a pack to apply'], ['logs', 'Open game diagnostics']]],
        ['Invite a player', 'Edit the same file together', 'Keep both players in the same world or on a compatible Fabric server. Open Explorer → Minecraft Collaboration.', [
            ['World owner', 'Click Invite a player and select a name. The player has two minutes to respond in Minecraft. Use Requests and permissions to change or revoke access.'],
            ['Joining player', 'Accept the invitation to read, edit and create files. If you haven’t received one, choose Request edit access or run /expertdata request.'],
            ['Both players', 'Click Open shared packs. Open the same file under Minecraft · Shared to see live changes, cursors and selections. Search shared packs and Active developers are in the same panel.']
        ], [['add', 'Invite a player'], ['request', 'Request edit access'], ['shared', 'Open shared packs']]],
        ['Set up the IDE', 'Bring your editor settings', 'Use Import VS Code Profile to select settings, keybindings, snippets and extensions from a local VS Code profile.', [
            ['Import what you use', 'Select your profile and the categories to copy. You can pick which extensions to install from the computer or from Open VSX. Minecraft uses its own profile.'],
            ['Manage extensions', 'Use the Extensions tab to browse, install, turn off or remove extensions. Install Local VSIX opens an extension package from disk.'],
            ['Run a game command', 'Run Minecraft Command sends a command to the world with your player’s permissions. Output → Minecraft shows the result.']
        ], [['profile', 'Import a VS Code profile'], ['extensions', 'Show Extensions']]]
    ]
};

const ru = {
    title: 'Первое знакомство', skip: 'Пропустить обучение', finish: 'Перейти к редактору', back: 'Назад', next: 'Дальше',
    progress: 'Шаг {step} из {total}', stepList: 'Шаги обучения',
    pages: [
        ['Навигация', 'Где лежат файлы', 'В одиночной игре Explorer открывает рабочие копии датапаков мира. Чтобы загрузить сохранённую версию в игру, выбери Apply Pack. В главном меню и на удалённом сервере он открывает игровой каталог твоей сборки.', [
            ['Открой файл', 'Двойной клик по файлу оставляет вкладку открытой. ПКМ по файлу или папке открывает меню с переименованием, удалением и другими действиями.'],
            ['Найди нужное', 'Ctrl+P ищет файлы, Ctrl+Shift+F ищет по содержимому. F1 открывает палитру. Введи ExpertDataCode, чтобы увидеть команды мода.'],
            ['Вернись в игру', 'Нажми Esc, ту же клавишу, которой открыл IDE (по умолчанию F8), или серый крестик. Ctrl и плюс/минус меняют масштаб IDE, Ctrl+0 сбрасывает его.']
        ], [['explorer', 'Показать Explorer']]],
        ['Создание пака', 'Создай или импортируй пак', 'Можно работать с папкой datapacks мира или выбрать Local pack drafts для отдельного черновика датапака или ресурс-пака.', [
            ['Начни с шаблона', 'Через F1 открой ExpertDataCode: Create Pack и выбери рабочую область, тип и ID пака.'],
            ['Добавь свои файлы', 'Import Pack ZIP открывает архив с pack.mcmeta в корне. Import File into Pack добавляет текстуру, модель, звук или другой файл. Export Pack ZIP сохраняет готовый пак.'],
            ['Редактируй и сохраняй', 'В .mcfunction и JSON доступны подсказки и панель Problems. PNG можно открыть из Explorer. Ctrl+S сохраняет изменения. Автосохранение по умолчанию выключено.']
        ], [['create', 'Создать пак'], ['import', 'Импортировать ZIP']]],
        ['Проверка в игре', 'Примени правки и проверь ошибки', 'Сохранение записывает файлы на диск. Применение загружает изменения в Minecraft.', [
            ['Примени изменения', 'Открой файл пака и нажми Ctrl+Alt+R или выбери Apply Pack. Датапак перезагружается на стороне мира, ресурс-пак можно посмотреть у себя в клиенте.'],
            ['Посмотри причину ошибки', 'Панель Problems помогает перейти к файлу. Open Game Diagnostics выводит сообщения перезагрузки и загрузчика в Output → Minecraft.'],
            ['Верни рабочую версию', 'Restore Previous Pack восстанавливает предыдущую применённую версию. Настройка expertdata.autoApply управляет автоматическим применением локальных паков после сохранения.']
        ], [['apply', 'Выбрать пак для применения'], ['logs', 'Открыть диагностику']]],
        ['Приглашение игрока', 'Редактируйте один файл вместе', 'Оба игрока должны быть в одном мире или на совместимом Fabric-сервере. Открой Explorer → Minecraft Collaboration.', [
            ['Владелец мира', 'Нажми «Пригласить игрока» и выбери имя. На ответ в Minecraft есть две минуты. В разделе «Заявки и права» можно изменить или отозвать доступ.'],
            ['Приглашённый игрок', 'Нажми «Принять», чтобы читать, менять и создавать файлы. Если приглашения нет, выбери «Запросить доступ» или введи /expertdata request.'],
            ['Оба игрока', 'Нажмите «Открыть общие паки» и откройте один файл из Minecraft · Shared. Там видно правки, курсоры и выделения друг друга.']
        ], [['add', 'Пригласить игрока'], ['request', 'Запросить доступ'], ['shared', 'Открыть общие паки']]],
        ['Настройки и плагины', 'Перенеси настройки редактора', 'Import VS Code Profile переносит выбранные настройки, горячие клавиши, сниппеты и расширения из профиля VS Code.', [
            ['Выбери, что перенести', 'Укажи профиль и категории импорта, затем выбери нужные расширения с компьютера или из Open VSX. Профиль редактора в Minecraft хранится отдельно.'],
            ['Управляй расширениями', 'Во вкладке Extensions можно искать, устанавливать, отключать и удалять расширения. Install Local VSIX открывает архив расширения с диска.'],
            ['Запускай игровые команды', 'Run Minecraft Command выполняет команду с правами твоего игрока. Результат появится в Output → Minecraft.']
        ], [['profile', 'Импортировать профиль VS Code'], ['extensions', 'Показать расширения']]]
    ]
};

function registerTour(vscode, context, language, output) {
    const text = language === 'ru_ru' ? ru : en;
    let panel;
    const open = () => {
        if (panel) return panel.reveal(vscode.ViewColumn.One);
        const view = vscode.window.createWebviewPanel('expertdata.gettingStarted', 'ExpertDataCode · ' + text.title,
            vscode.ViewColumn.One, { enableScripts: true, localResourceRoots: [] });
        panel = view;
        const messages = view.webview.onDidReceiveMessage(async message => {
            try {
                if (message?.type === 'ready') {
                    if (context.globalState.get(seenKey, 0) < revision) await context.globalState.update(seenKey, revision);
                } else if (message?.type === 'close') {
                    view.dispose();
                } else if (message?.type === 'action' && Object.hasOwn(actions, message.action)) {
                    await vscode.commands.executeCommand(actions[message.action]);
                }
            } catch (error) {
                output.appendLine(error.message);
            }
        });
        view.onDidDispose(() => { messages.dispose(); panel = undefined; });
        view.webview.html = render(text, language === 'ru_ru' ? 'ru' : 'en');
    };
    context.subscriptions.push(vscode.commands.registerCommand('expertdata.tour', open), { dispose: () => panel?.dispose() });
    if (context.globalState.get(seenKey, 0) < revision) open();
}

const escape = text => text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

function render(text, lang) {
    const nonce = randomBytes(18).toString('base64');
    const steps = text.pages.map(([title], index) => `<li><button data-step="${index}">${escape(title)}</button></li>`).join('');
    const pages = text.pages.map(([, title, description, details, links], index) => `
        <section data-page="${index}" ${index ? 'hidden' : ''}>
            <h2 tabindex="-1">${escape(title)}</h2><p class="lead">${escape(description)}</p>
            <dl>${details.map(([label, detail]) => `<div><dt>${escape(label)}</dt><dd>${escape(detail)}</dd></div>`).join('')}</dl>
            <div class="actions">${links.map(([action, label]) => `<button data-action="${action}">${escape(label)}</button>`).join('')}</div>
        </section>`).join('');
    return `<!DOCTYPE html>
<html lang="${lang}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'nonce-${nonce}'; style-src 'nonce-${nonce}'">
<title>${escape(text.title)}</title><style nonce="${nonce}">
    * { box-sizing: border-box }
    body { margin: 0; color: var(--vscode-editor-foreground); background: var(--vscode-editor-background);
        font: var(--vscode-font-size, 13px)/1.55 var(--vscode-font-family, sans-serif) }
    main { max-width: 1030px; margin: auto; padding: clamp(16px, 3.4vw, 42px) clamp(18px, 4vw, 48px) }
    header { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 20px }
    h1 { font-size: clamp(24px, 3.2vw, 38px); line-height: 1.12; margin: 0 0 6px }
    .progress, .lead, dd { color: var(--vscode-descriptionForeground) }
    .layout { display: grid; grid-template-columns: minmax(138px, 166px) minmax(0, 1fr); gap: clamp(14px, 2.6vw, 28px) }
    nav ol { list-style: none; padding: 0; margin: 0; display: grid; gap: 5px }
    button { font: inherit; color: var(--vscode-button-secondaryForeground); background: var(--vscode-button-secondaryBackground);
        border: 1px solid var(--vscode-button-border, transparent); border-radius: 4px; padding: 6px 12px; cursor: pointer }
    button:hover { background: var(--vscode-button-secondaryHoverBackground) }
    button:focus-visible { outline: 2px solid var(--vscode-focusBorder); outline-offset: 2px }
    nav button { width: 100%; text-align: left; min-height: 36px; background: transparent; color: inherit; border-inline-start: 3px solid transparent }
    nav button[aria-current="step"] { background: var(--vscode-list-inactiveSelectionBackground); color: var(--vscode-list-inactiveSelectionForeground);
        border-inline-start-color: var(--vscode-focusBorder); font-weight: 600 }
    section { border: 1px solid var(--vscode-widget-border, var(--vscode-editorWidget-border, #5555));
        border-radius: 8px; background: var(--vscode-editorWidget-background); padding: clamp(15px, 2.4vw, 25px) }
    h2 { font-size: clamp(20px, 2.8vw, 28px); line-height: 1.2; margin: 0; outline: none }
    .lead { font-size: 1.08em; margin: 9px 0 14px }
    dl { margin: 0 0 14px }
    dl div { padding: 8px 0; border-top: 1px solid var(--vscode-widget-border, #8884) }
    dt { font-weight: 650 }
    dd { margin: 3px 0 0 }
    .actions, footer { display: flex; flex-wrap: wrap; gap: 8px }
    footer { justify-content: flex-end; margin-top: 14px }
    .ghost { background: transparent; color: var(--vscode-descriptionForeground); border-color: transparent }
    .primary { color: var(--vscode-button-foreground); background: var(--vscode-button-background) }
    .primary:hover { background: var(--vscode-button-hoverBackground) }
    @media (max-width: 660px) {
        .layout { grid-template-columns: minmax(0, 1fr) }
        nav ol { display: flex; flex-wrap: wrap }
        nav button { width: auto; min-height: 30px }
    }
</style></head><body><main>
    <header><div><h1>${escape(text.title)}</h1><div class="progress" id="progress" aria-live="polite"></div></div>
        <button class="ghost" id="skip">${escape(text.skip)}</button></header>
    <div class="layout"><nav aria-label="${escape(text.stepList)}"><ol>${steps}</ol></nav><div>${pages}
        <footer><button id="back">${escape(text.back)}</button><button id="next" class="primary">${escape(text.next)}</button></footer>
    </div></div>
</main><script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    const text = ${JSON.stringify({ progress: text.progress, next: text.next, finish: text.finish })};
    const steps = [...document.querySelectorAll('[data-step]')];
    const pages = [...document.querySelectorAll('[data-page]')];
    let current = 0;
    const back = document.querySelector('#back');
    const next = document.querySelector('#next');
    function select(index, focus) {
        current = index;
        steps.forEach((step, i) => step.setAttribute('aria-current', i === index ? 'step' : 'false'));
        pages.forEach((page, i) => page.hidden = i !== index);
        back.hidden = index === 0;
        next.textContent = index === pages.length - 1 ? text.finish : text.next;
        document.querySelector('#progress').textContent = text.progress.replace('{step}', index + 1).replace('{total}', pages.length);
        vscode.setState(index);
        if (focus) pages[index].querySelector('h2').focus();
    }
    const close = () => vscode.postMessage({ type: 'close' });
    document.querySelector('#skip').onclick = close;
    back.onclick = () => select(current - 1, true);
    next.onclick = () => current === pages.length - 1 ? close() : select(current + 1, true);
    steps.forEach((step, index) => step.onclick = () => select(index, true));
    document.querySelectorAll('[data-action]').forEach(button => button.onclick = () =>
        vscode.postMessage({ type: 'action', action: button.dataset.action }));
    const saved = vscode.getState();
    select(Number.isInteger(saved) && saved >= 0 && saved < pages.length ? saved : 0, false);
    vscode.postMessage({ type: 'ready' });
</script></body></html>`;
}

module.exports = { registerTour };
