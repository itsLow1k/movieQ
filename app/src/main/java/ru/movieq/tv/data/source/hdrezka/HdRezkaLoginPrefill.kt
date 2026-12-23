package ru.movieq.tv.data.source.hdrezka

import org.json.JSONObject

internal fun hdRezkaLoginPrefillScript(
    address: String,
    credentials: HdRezkaCredentials,
    openLoginPopup: Boolean = false
): String {
    val origin = checkNotNull(HdRezkaSite.origin(address)).toString().removeSuffix("/")
    return """
        (() => {
            const origin = ${JSONObject.quote(origin)};
            if (window.location.origin !== origin) return 'wrong-origin';
            if (document.readyState === 'loading') return 'waiting';
            const visible = element => element.getClientRects().length > 0 &&
                getComputedStyle(element).visibility === 'visible';
            const password = Array.from(document.querySelectorAll('input[type=password]')).find(visible);
            if (!password) {
                if ($openLoginPopup) {
                    const opener = Array.from(document.querySelectorAll('a.login-link-popup, button.login-link-popup')).find(visible);
                    if (opener) {
                        opener.click();
                        return 'opening';
                    }
                }
                return 'missing-form';
            }
            const form = password.form;
            if (form && new URL(form.action || window.location.href, window.location.href).origin !== origin) return 'wrong-origin';
            const selector = 'input[name=login_name],input[name=email],input[type=email],input[name=login],input[name=username],input[autocomplete=username]';
            const login = Array.from((form || document).querySelectorAll(selector)).find(visible);
            if (!login) return 'missing-form';
            const submit = form && Array.from(form.querySelectorAll(
                'button[type=submit],input[type=submit],button:not([type]),button.login_button'
            )).find(visible);
            if (submit && submit.hasAttribute('formaction') &&
                new URL(submit.getAttribute('formaction'), document.baseURI).origin !== origin) {
                return 'wrong-origin';
            }
            const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
            const fill = (element, value) => {
                setter.call(element, value);
                element.dispatchEvent(new Event('input', {bubbles:true}));
                element.dispatchEvent(new Event('change', {bubbles:true}));
            };
            fill(login, ${JSONObject.quote(credentials.login)});
            fill(password, ${JSONObject.quote(credentials.password)});
            if (!form) return 'filled';
            if (submit) {
                if (submit.disabled) return 'filled';
                submit.click();
            } else if (typeof form.requestSubmit === 'function') {
                form.requestSubmit();
            } else {
                return 'filled';
            }
            return 'submitted';
        })()
    """.trimIndent()
}
