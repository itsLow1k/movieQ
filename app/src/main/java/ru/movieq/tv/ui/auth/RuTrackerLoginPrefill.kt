package ru.movieq.tv.ui.auth

import org.json.JSONObject
import ru.movieq.tv.config.RuTrackerSite
import ru.movieq.tv.data.SessionRepository
import ru.movieq.tv.data.source.rutracker.RuTrackerPagePolicy

internal fun buildLoginPrefillScript(
    site: RuTrackerSite,
    credentials: SessionRepository.RuTrackerCredentials,
    expectedUrl: String
): String {
    val login = JSONObject.quote(credentials.login)
    val password = JSONObject.quote(credentials.password)
    val expectedDocument = JSONObject.quote(expectedUrl)
    val inspect = RuTrackerPagePolicy.documentInspectionFunction(site)
    return """
        (function() {
          try {
            if (location.href !== $expectedDocument) return;
            var pageUrl = new URL(location.href);
            if (pageUrl.protocol !== 'https:' || (pageUrl.port && pageUrl.port !== '443') || pageUrl.username || pageUrl.password ||
                !(pageUrl.hostname === '${site.host}' || pageUrl.hostname.endsWith('.${site.host}'))) return;
            var inspect = $inspect;
            var state = inspect(document);
            if (state.problem && state.problem !== '${RuTrackerPagePolicy.LOGIN}' && state.problem !== '${RuTrackerPagePolicy.CAPTCHA}') return;
            var needsCaptcha = state.problem === '${RuTrackerPagePolicy.CAPTCHA}';
            var login = $login;
            var password = $password;
            var inputs = Array.prototype.slice.call(document.querySelectorAll('input'));
            var forms = Array.prototype.slice.call(document.forms || []);
            function text(v) { return (v || '').toString().toLowerCase(); }
            function visible(el) {
              if (!el) return false;
              var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
              var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
              return !!el && (!style || (style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0')) && (!rect || (rect.width > 0 && rect.height > 0));
            }
            function scoreLogin(el) {
              var s = text(el.name) + ' ' + text(el.id) + ' ' + text(el.autocomplete) + ' ' + text(el.placeholder) + ' ' + text(el.getAttribute('aria-label'));
              var score = 0;
              if (s.indexOf('login_username') >= 0) score += 100;
              if (s.indexOf('username') >= 0 || s.indexOf('user') >= 0 || s.indexOf('login') >= 0) score += 40;
              if (s.indexOf('email') >= 0) score += 10;
              if (text(el.type) === 'text' || text(el.type) === 'email' || !el.type) score += 10;
              return score;
            }
            function setNativeValue(el, value) {
              if (!el || !value) return false;
              el.focus && el.focus();
              var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
              var descriptor = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
              if (descriptor && descriptor.set) descriptor.set.call(el, value); else el.value = value;
              el.setAttribute('value', value);
              el.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, cancelable: true }));
              el.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
              el.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, cancelable: true }));
              el.dispatchEvent(new Event('change', { bubbles: true, cancelable: true }));
              el.blur && el.blur();
              return el.value === value;
            }
            function scoreSubmit(el) {
              var s = text(el.name) + ' ' + text(el.id) + ' ' + text(el.value) + ' ' + text(el.textContent) + ' ' + text(el.getAttribute('aria-label'));
              var score = 0;
              if (s.indexOf('login') >= 0 || s.indexOf('вход') >= 0 || s.indexOf('войти') >= 0) score += 60;
              if (text(el.type) === 'submit') score += 40;
              return score;
            }
            function findSubmitButton(loginEl, passwordEl) {
              var form = (passwordEl && passwordEl.form) || (loginEl && loginEl.form) || null;
              var scope = form || document;
              var buttons = Array.prototype.slice.call(scope.querySelectorAll('input,button'))
                .filter(function(el) {
                  var type = text(el.type);
                  return visible(el) && (type === 'submit' || type === 'button' || el.tagName.toLowerCase() === 'button');
                })
                .sort(function(a, b) { return scoreSubmit(b) - scoreSubmit(a); });
              return buttons[0] || null;
            }
            function bySelector(selector) { try { var el = document.querySelector(selector); return visible(el) ? el : null; } catch (e) { return null; } }
            var loginInput = bySelector('input[name="login_username"]')
              || bySelector('#login_username')
              || bySelector('input[name="username"]')
              || bySelector('input[name="login"]')
              || inputs
                .filter(function(el) { return visible(el) && text(el.type) !== 'hidden' && text(el.type) !== 'password' && text(el.type) !== 'submit' && text(el.type) !== 'button' && text(el.type) !== 'checkbox'; })
                .sort(function(a, b) { return scoreLogin(b) - scoreLogin(a); })[0]
              || null;
            var passwordInput = bySelector('input[name="login_password"]')
              || bySelector('#login_password')
              || bySelector('input[name="password"]')
              || inputs.filter(function(el) { return text(el.type) === 'password' && visible(el); })[0]
              || null;
            var targetForm = (passwordInput && passwordInput.form) || (loginInput && loginInput.form);
            if (targetForm && new URL(targetForm.action || location.href, location.href).origin !== location.origin) return;
            var filledLogin = setNativeValue(loginInput, login);
            var filledPassword = setNativeValue(passwordInput, password);
            var submitButton = findSubmitButton(loginInput, passwordInput);
            var submitClicked = false;
            if (filledLogin && filledPassword && submitButton && !needsCaptcha) {
              submitClicked = true;
              setTimeout(function() {
                if (location.href !== $expectedDocument || !document.documentElement.contains(submitButton)) return;
                try {
                  submitButton.focus && submitButton.focus();
                  submitButton.click();
                } catch (clickError) {
                  if (submitButton.form) submitButton.form.submit();
                }
              }, 180);
            } else if (loginInput) {
              loginInput.focus && loginInput.focus();
            }
            return JSON.stringify({
              url: location.href,
              title: document.title,
              isCloudflare: /cloudflare|checking your browser|just a moment/i.test(document.title + ' ' + document.body.innerText),
              forms: forms.map(function(form) { return { action: form.action, method: form.method, id: form.id, name: form.name }; }).slice(0, 8),
              inputs: inputs.map(function(input) { return { type: input.type, name: input.name, id: input.id, autocomplete: input.autocomplete, placeholder: input.placeholder }; }).slice(0, 20),
              loginFound: !!loginInput,
              passwordFound: !!passwordInput,
              loginName: loginInput ? loginInput.name : '',
              passwordName: passwordInput ? passwordInput.name : '',
              submitFound: !!submitButton,
              submitText: submitButton ? (submitButton.value || submitButton.textContent || submitButton.name || submitButton.id || '') : '',
              submitClicked: submitClicked,
              loginValueLength: loginInput ? loginInput.value.length : -1,
              passwordValueLength: passwordInput ? passwordInput.value.length : -1,
              filledLogin: filledLogin,
              filledPassword: filledPassword
            });
          } catch (e) {
            return JSON.stringify({ error: String(e && (e.stack || e.message) || e) });
          }
        })();
    """.trimIndent()
}
