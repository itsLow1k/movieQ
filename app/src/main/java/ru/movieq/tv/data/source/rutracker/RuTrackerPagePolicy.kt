package ru.movieq.tv.data.source.rutracker

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.movieq.tv.config.RuTrackerSite

/** A session cookie is only a candidate. The loaded document decides whether login is complete. */
object RuTrackerPagePolicy {
    const val CLOUDFLARE = "Cloudflare просит повторную проверку."
    const val CAPTCHA = "Пройдите капчу на странице сайта."
    const val LOGIN = "Необходимо войти в RuTracker на странице сайта."
    const val LOGIN_CAPTCHA = "Войдите в RuTracker и пройдите капчу на странице сайта."
    const val SESSION_PROBE_PATH = "/forum/tracker.php?nm=rutorrent_session_check_7f3a9"

    fun requiresLogin(problem: String) = problem == LOGIN || problem == LOGIN_CAPTCHA

    private val cloudflare = Regex(
        """<title[^>]*>\s*(?:just a moment|attention required|checking your browser|один момент|секундочку|проверка вашего браузера)[\s.!…<]|id\s*=\s*["'](?:challenge-form|challenge-running|challenge-stage|cf-challenge-running|cf-chl-widget-[\w-]+)["']|(?:window\.)?_cf_chl_opt\s*=""",
        RegexOption.IGNORE_CASE
    )
    private val captcha = Regex(
        """<(?:input|img|iframe|div)\b[^>]*(?:(?:name|id|class)\s*=\s*["'][^"']*(?:captcha|cap_code|cf-turnstile)[^"']*["']|src\s*=\s*["'][^"']*(?:captcha|challenges\.cloudflare\.com)[^"']*["'])""",
        RegexOption.IGNORE_CASE
    )
    private val login = Regex("""<input\b[^>]*name\s*=\s*["'](?:login_username|login_password)["']""", RegexOption.IGNORE_CASE)
    private val loggedOut = Regex("""необходимо авторизоваться|вы не авторизованы""", RegexOption.IGNORE_CASE)
    private val logoutLink = Regex("""(?:^|/)login\.php\?(?:[^#]*&)?(?:logout(?:=[^&#]*)?|mode=logout)(?:[&#]|$)""", RegexOption.IGNORE_CASE)
    private val trackerContent = Regex(
        """id\s*=\s*["']tor-tbl["']|class\s*=\s*["'][^"']*torTopic|результат(?:ов|ы) поиска|поиск не дал результатов|>\s*(?:ничего )?не найдено[.!…]?\s*<""",
        RegexOption.IGNORE_CASE
    )

    fun isChallengeResponse(url: String?, site: RuTrackerSite, headers: Map<String, String>? = null): Boolean {
        val page = url?.toHttpUrlOrNull() ?: return false
        if (page.host != site.host || !RuTrackerRequestPolicy.isTrusted(page, site)) return false
        return page.encodedPath.startsWith("/cdn-cgi/challenge-platform/") ||
            headers?.any { (name, value) ->
                name.equals("cf-mitigated", true) && value.equals("challenge", true)
            } == true
    }

    fun detectProblem(html: String?): String = when {
        html.isNullOrBlank() -> "RuTracker вернул пустую страницу"
        cloudflare.containsMatchIn(html) -> CLOUDFLARE
        captcha.containsMatchIn(html) && login.containsMatchIn(html) -> LOGIN_CAPTCHA
        captcha.containsMatchIn(html) -> CAPTCHA
        login.containsMatchIn(html) || loggedOut.containsMatchIn(html) -> LOGIN
        else -> ""
    }

    fun hasSessionCookies(cookies: String?): Boolean {
        val values = cookies.orEmpty().split(';').mapNotNull {
            val pair = it.trim().split('=', limit = 2)
            if (pair.size == 2) pair[0] to pair[1].trim() else null
        }.toMap()
        return listOf("bb_session", "bb_data", "bb_password").any {
            values[it]?.let { value -> value.isNotEmpty() && value != "0" && value != "deleted" } == true
        } || (values["bb_userid"]?.toLongOrNull() ?: 0) > 0
    }

    fun isNormalTrackerPage(html: String?): Boolean = !html.isNullOrBlank() &&
        detectProblem(html).isEmpty() && html.contains("tracker.php", ignoreCase = true) && trackerContent.containsMatchIn(html)

    private fun Regex.javascript(): String = "/${pattern.replace("/", "\\/")}/i"

    fun isLogoutLink(href: String): Boolean = logoutLink.containsMatchIn(href)

    /** Used both on live WebViews and on detached documents returned by fetch. */
    fun documentInspectionFunction(site: RuTrackerSite = RuTrackerSite.DEFAULT): String = """
        function(doc) {
          var html = doc.documentElement ? doc.documentElement.outerHTML : '';
          var problem = '';
          if (${cloudflare.javascript()}.test(html)) problem = '$CLOUDFLARE';
          else if (${captcha.javascript()}.test(html)) problem = '$CAPTCHA';
          else if (${login.javascript()}.test(html) || ${loggedOut.javascript()}.test(doc.body ? doc.body.textContent : '')) problem = '$LOGIN';
          var links;
          function hasLink(matches) {
            if (!links) links = doc.querySelectorAll('a[href]');
            return Array.prototype.some.call(links, matches);
          }
          // DOMParser does not execute scripts on fetched pages. Read the site flag as data.
          var config = Array.prototype.filter.call(doc.querySelectorAll('head script'), function(script) {
            return /^\s*window\.BB\s*=\s*\{/.test(script.textContent);
          })[0];
          var guest = config && /\bIS_GUEST\s*:\s*(?:!!(['"])(1?)\1|(true|false))\s*[,}]/.exec(config.textContent);
          var loggedIn = guest ? (guest[2] === '' || guest[3] === 'false') : hasLink(function(link) {
            var href = link.getAttribute('href') || '';
            if (!${logoutLink.javascript()}.test(href)) return false;
            try {
              var target = new URL(href, '${site.forumUrl}');
              return target.origin === '${site.origin}' && target.pathname === '/forum/login.php';
            } catch (e) { return false; }
          });
          var ready = !doc.readyState || doc.readyState === 'interactive' || doc.readyState === 'complete';
          var trackerMarkup = /tracker\.php/i.test(html) && ${trackerContent.javascript()}.test(html);
          var title = (doc.title || '').toLowerCase();
          var trackerTitle = title.includes('${site.host}') || title.includes('${RuTrackerSite.DEFAULT.host}') || title.includes('${RuTrackerSite.LEGACY.host}');
          var forumMarkup = trackerTitle && /tracker\.php/i.test(html) && hasLink(function(link) {
            return /(?:^|\/)viewforum\.php\?(?:[^#]*&)?f=\d+/i.test(link.getAttribute('href') || '');
          });
          // Guest sessions can render a real tracker table and set bb_session.
          if (ready && !problem && !loggedIn && (trackerMarkup || forumMarkup)) problem = '$LOGIN';
          var normalTrackerPage = !problem && trackerMarkup;
          var normalForumPage = !problem && forumMarkup;
          var normalLoginPage = Array.prototype.some.call(doc.querySelectorAll('form'), function(form) {
            if (!form.querySelector('input[name="login_username"]') || !form.querySelector('input[name="login_password"][type="password"]')) return false;
            try {
              var action = new URL(form.getAttribute('action') || 'login.php', '${site.forumUrl}');
              return action.origin === '${site.origin}' && action.pathname === '/forum/login.php';
            } catch (e) { return false; }
          }) || (problem === '$LOGIN' && (trackerMarkup || forumMarkup));
          var searchProblem = problem === '$CAPTCHA' && (normalLoginPage || ${login.javascript()}.test(html)) ? '$LOGIN_CAPTCHA' : problem;
          return { problem: problem, searchProblem: searchProblem, loggedIn: loggedIn, ready: ready, normalTrackerPage: normalTrackerPage, normalForumPage: normalForumPage, normalLoginPage: normalLoginPage };
        }
    """.trimIndent()

    fun inspectionScript(site: RuTrackerSite = RuTrackerSite.DEFAULT): String =
        "(function(){var inspect=${documentInspectionFunction(site)};var result=inspect(document);result.url=location.href;return JSON.stringify(result);})()"

    /** Fetch uses the live WebView cookie jar without navigating away from the login page. */
    fun authInspectionScript(hasCookies: Boolean, site: RuTrackerSite = RuTrackerSite.DEFAULT): String = """
        (function() {
          var inspect = ${documentInspectionFunction(site)};
          var result = inspect(document);
          result.url = location.href;
          if (location.origin !== '${site.origin}' || !result.ready || result.problem || !$hasCookies) return JSON.stringify(result);
          if (location.pathname === '/forum/tracker.php' && result.normalTrackerPage && result.loggedIn) {
            result.sessionVerified = true;
            return JSON.stringify(result);
          }
          // Old TV WebViews lack cancellable fetch. Verify the fixed same-origin page visibly.
          if (typeof AbortController !== 'function' || typeof fetch !== 'function' || typeof TextDecoder !== 'function') {
            result.manualVerification = !!result.loggedIn && location.pathname !== '/forum/tracker.php';
            return JSON.stringify(result);
          }
          var key = '__ruTorrentAuthVerification';
          var previous = window[key];
          if (!previous || (!previous.pending && !previous.verified && !previous.manual && Date.now() - previous.started > 5000)) {
            var probe = {pending: true, verified: false, started: Date.now()};
            window[key] = probe;
            var controller = new AbortController();
            var timer = setTimeout(function() { controller.abort(); }, 10000);
            fetch('$SESSION_PROBE_PATH', {
              credentials: 'same-origin', cache: 'no-store', signal: controller.signal
            }).then(function(response) {
              var url = new URL(response.url);
              if (url.origin !== location.origin) throw new Error('Redirect');
              if (response.headers.get('cf-mitigated') === 'challenge' || url.pathname.startsWith('/cdn-cgi/challenge-platform/')) {
                probe.problem = '$CLOUDFLARE';
                return null;
              }
              if (url.pathname !== '/forum/tracker.php' && url.pathname !== '/forum/login.php') throw new Error('Redirect');
              probe.ok = response.ok && url.pathname === '/forum/tracker.php';
              return response.arrayBuffer();
            }).then(function(bytes) {
              if (!bytes) return;
              var html = new TextDecoder('windows-1251').decode(bytes);
              var state = inspect(new DOMParser().parseFromString(html, 'text/html'));
              probe.verified = probe.ok && state.normalTrackerPage && state.loggedIn;
              probe.problem = state.problem;
            }).catch(function() {
              probe.problem = 'Не удалось проверить сессию. Повторяю проверку…';
            }).then(function() {
              clearTimeout(timer);
              probe.manual = probe.problem === '$CLOUDFLARE' || probe.problem === '$CAPTCHA';
              probe.pending = false;
            });
          }
          var current = window[key];
          result.sessionVerified = current.verified;
          result.verifyingSession = current.pending;
          result.manualVerification = current.manual === true;
          if (current.problem) result.problem = current.problem;
          return JSON.stringify(result);
        })()
    """.trimIndent()
}
