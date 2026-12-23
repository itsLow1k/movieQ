package ru.movieq.tv.data.source.hdrezka

import org.json.JSONObject

internal fun hdRezkaLoginPrefillScript(address: String, credentials: HdRezkaCredentials): String {
    val origin = checkNotNull(HdRezkaSite.origin(address)).toString().removeSuffix("/")
    return """
        (() => {
            const origin = ${JSONObject.quote(origin)};
            if (window.location.origin !== origin) return 'wrong-origin';
            const visible = element => element.getClientRects().length > 0;
            const password = Array.from(document.querySelectorAll('input[type=password]')).find(visible);
            if (!password) return 'missing-form';
            const form = password.form;
            if (form && new URL(form.action || window.location.href, window.location.href).origin !== origin) return 'wrong-origin';
            const selector = 'input[name=login_name],input[name=email],input[type=email],input[name=login],input[name=username],input[autocomplete=username]';
            const login = Array.from((form || document).querySelectorAll(selector)).find(visible);
            if (!login) return 'missing-form';
            const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
            const fill = (element, value) => {
                setter.call(element, value);
                element.dispatchEvent(new Event('input', {bubbles:true}));
                element.dispatchEvent(new Event('change', {bubbles:true}));
            };
            fill(login, ${JSONObject.quote(credentials.login)});
            fill(password, ${JSONObject.quote(credentials.password)});
            if (!form) return 'filled';
            const submit = form.querySelector('button[type=submit],input[type=submit],button:not([type])');
            if (submit) submit.click();
            else form.requestSubmit();
            return 'submitted';
        })()
    """.trimIndent()
}
