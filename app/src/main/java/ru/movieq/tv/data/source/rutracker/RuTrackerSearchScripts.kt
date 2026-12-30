package ru.movieq.tv.data.source.rutracker

import ru.movieq.tv.config.RuTrackerSite

/** Generates the scripts executed by the RuTracker search WebView. */
internal class RuTrackerSearchScripts(private val site: RuTrackerSite) {
    private val documentInspectionFunction by lazy { RuTrackerPagePolicy.documentInspectionFunction(site) }

    private val documentExtractionFunction: String by lazy {
        "function(doc,baseUrl){" +
            "var arr=[];var seen={};" +
            // Идём по строкам с реальной ссылкой скачивания. Класс torTopic на
            // фактической выдаче присутствует не всегда, поэтому строгий селектор
            // по классу ломает поиск. Среди viewtopic-ссылок строки выбираем ссылку
            // с тем же topic id, что и dl.php, предпочитая torTopic, затем самый
            // длинный текст — так короткая служебная ссылка "VPN" не подменяет заголовок.
            "var rows=doc.querySelectorAll('tr');" +
            "for(var i=0;i<rows.length&&arr.length<$MAX_PARSED_TORRENTS;i++){" +
            "var tr=rows[i];var dl=tr.querySelector('a[href*=\"dl.php?t=\"]');if(!dl||dl.closest('tr')!==tr)continue;" +
            "var dlRaw=dl.getAttribute('href')||dl.href||'';var dlMatch=dlRaw.match(/[?&]t=(\\d+)/);if(!dlMatch)continue;var topicId=dlMatch[1];" +
            "var candidates=tr.querySelectorAll('a[href*=\"viewtopic.php?t=\"]');var a=null,bestLen=-1,title='';" +
            "for(var c=0;c<candidates.length;c++){var candidate=candidates[c];var candidateRaw=candidate.getAttribute('href')||candidate.href||'';var candidateMatch=candidateRaw.match(/[?&]t=(\\d+)/);if(!candidateMatch||candidateMatch[1]!==topicId)continue;var candidateTitle=(candidate.innerText||candidate.textContent||'').replace(/\\s+/g,' ').trim();var preferred=candidate.classList&&candidate.classList.contains('torTopic');var score=(preferred?100000:0)+candidateTitle.length;if(score>bestLen){a=candidate;bestLen=score;title=candidateTitle;}}if(!a)continue;" +
            "var raw=a.getAttribute('href')||a.href||'';var href='';" +
            "try{href=new URL(raw,baseUrl).href;}catch(e){href=raw;}" +
            "if(!href||!title||seen[href])continue;seen[href]=true;" +
            "var dlHref='';" +
            "try{dlHref=new URL(dlRaw,baseUrl).href;}catch(e){dlHref=dlRaw;}if(!dlHref)continue;" +
            "var forumNode=tr?tr.querySelector('a[href*=\"viewforum.php?f=\"], td.f-name a, .f-name a'):null;" +
            "var forum=(forumNode?(forumNode.innerText||forumNode.textContent||''):'').replace(/\\s+/g,' ').trim();" +
            "var forumMatch=forumNode?(forumNode.getAttribute('href')||'').match(/[?&]f=(\\d+)/):null;var forumId=forumMatch?parseInt(forumMatch[1],10):0;" +
            "var size=dl?(dl.innerText||dl.textContent||'').replace(/\\s+/g,' ').trim():'';" +
            "var seedNode=tr?tr.querySelector('td.seedmed, td.seed, .seedmed, .seed'):null;var seeds=seedNode?(seedNode.innerText||seedNode.textContent||'').replace(/\\s+/g,' ').trim():'';" +
            "var peers='';try{var leechNode=tr?tr.querySelector('td.leechmed, td.leech, .leechmed, .leech'):null;peers=leechNode?(leechNode.innerText||leechNode.textContent||'').replace(/\\s+/g,' ').trim():'';}catch(e){}" +
            // Read only the upload column. If only flattened text is available, use its tail after the title.
            "var dateCell=tr.cells&&tr.cells[tr.cells.length-1];var dateNode=dateCell||tr;" +
            "var dateText=(dateNode.innerText||dateNode.textContent||'').replace(/\\s+/g,' ').trim();" +
            "if(!dateCell)dateText=dateText.split(title).pop().trim();" +
            "var dateMatch=dateText.match(/(?:^|\\s)($ADDED_DATE_PATTERN)$/i);" +
            "arr.push({title:title,url:href,downloadUrl:dlHref,size:size,seeds:seeds,peers:peers,addedDate:dateMatch?dateMatch[1]:'',forum:forum,forumId:forumId});}" +
            "return arr;}"
    }

    // The first page returns both results and pagination in one WebView round trip.
    // Remaining pages reuse documentExtractionFunction and never request pagination.
    private val combinedExtractionScript: String by lazy {
        "(function(){" +
            "var inspect=$documentInspectionFunction;var state=inspect(document);" +
            // Keep reporting login and challenge state, but never scan rows that Kotlin will discard.
            "if(!state.ready||state.problem){state.sessionProblem=state.searchProblem;state.pageUrl=location.href;return JSON.stringify(state);}" +
            "var extract=$documentExtractionFunction;var arr=extract(document,window.location.href);" +
            "var current=new URL(window.location.href);" +
            "var currentStart=parseInt(current.searchParams.get('start')||'0',10)||0;" +
            "var bestStart=-1;var bestHref='';" +
            "var maxStart=currentStart;" +
            "var pgLinks=document.querySelectorAll('a[href*=\"tracker.php\"][href*=\"start=\"]');" +
            "for(var j=0;j<pgLinks.length;j++){" +
            "var pgHref=pgLinks[j].href||pgLinks[j].getAttribute('href')||'';" +
            "if(!pgHref){continue;}" +
            "try{" +
            "var pgUrl=new URL(pgHref,window.location.href);" +
            "var start=parseInt(pgUrl.searchParams.get('start')||'0',10)||0;" +
            "if(start>maxStart){maxStart=start;}" +
            "if(start>currentStart&&(bestStart<0||start<bestStart)){bestStart=start;bestHref=pgUrl.href;}" +
            "}catch(e){}" +
            "}" +
            "return JSON.stringify({items:arr,nextUrl:bestHref,maxStart:maxStart,sessionProblem:state.searchProblem,ready:state.ready,loggedIn:state.loggedIn,pageUrl:location.href,normalTrackerPage:state.normalTrackerPage});" +
            "})()"
    }

    fun buildCombinedExtractionScript(): String = combinedExtractionScript

    // URLSearchParams decodes as UTF-8, collapsing distinct Windows-1251 query bytes to U+FFFD.
    // Compare form bytes, keeping repeated keys in order while allowing reordered parameters.
    private val pageQueryKey = """
        function pageQueryKey(url) {
          function decode(value) {
            return value.replace(/\+/g, ' ').replace(/%([a-f0-9]{2})/gi, function(_, hex) {
              return String.fromCharCode(parseInt(hex, 16));
            });
          }
          var fields = Object.create(null);
          url.search.slice(1).split('&').forEach(function(pair) {
            if (!pair) return;
            var parts = pair.split('='), name = decode(parts.shift());
            if (!fields[name]) fields[name] = [];
            fields[name].push(decode(parts.join('=')));
          });
          return JSON.stringify(Object.keys(fields).sort().map(function(key) { return [key, fields[key]]; }));
        }
    """.trimIndent()

    fun buildPaginatedFetchScript(
        runId: String,
        pageUrls: List<String>,
        totalPages: Int,
        maxConcurrentRequests: Int,
        pageTimeoutMs: Long
    ): String {
        val urlsJson = pageUrls.joinToString(prefix = "[", postfix = "]") { quoteJavascriptString(it) }
        val quotedRunId = quoteJavascriptString(runId)
        return "(function(){" +
            "if(window.__ruTrackerFetchCancel)window.__ruTrackerFetchCancel();" +
            "var runId=$quotedRunId,urls=$urlsJson,total=$totalPages,next=0,done=1,stopped=false,controllers=[];" +
            "var extract=$documentExtractionFunction,bridge=window.RuTrackerSearchBridge;if(!bridge){return;}" +
            "window.__ruTrackerFetchRunId=runId;function active(){return !stopped&&window.__ruTrackerFetchRunId===runId;}function now(){return performance.now();}" +
            "function trusted(x){return x.origin==='${site.origin}'&&!x.username&&!x.password;}" +
            pageQueryKey +
            "var inspect=$documentInspectionFunction;" +
            "function challenge(url,p){if(!active())return;stopped=true;bridge.onChallenge(runId,url,p);controllers.forEach(function(x){try{x.abort();}catch(e){}});}" +
            "function finishOne(){done++;return done;}" +
            "function decodeWindows1251(bytes){try{var text=new TextDecoder('windows-1251').decode(bytes);if(text.indexOf('\ufffd')<0)return text;}catch(e){}var map='ЂЃ‚ѓ„…†‡€‰Љ‹ЊЌЋЏђ‘’“”•–—�™љ›њќћџ ЎўЈ¤Ґ¦§Ё©Є«¬­®Ї°±Ііґµ¶·ё№є»јЅѕї';var out='',a=new Uint8Array(bytes);for(var i=0;i<a.length;i++){var b=a[i];out+=b<128?String.fromCharCode(b):b>=192?String.fromCharCode(1040+b-192):map.charAt(b-128);}return out;}" +
            "async function load(url){if(!active())return;var c=new AbortController();controllers.push(c);var started=now();var timer=setTimeout(function(){c.abort();},$pageTimeoutMs);try{" +
            "var requested=new URL(url,location.href);if(!trusted(requested)||requested.pathname!=='/forum/tracker.php')throw new Error('untrusted-url');" +
            "var r=await fetch(url,{credentials:'same-origin',cache:'no-store',signal:c.signal});" +
            "if(!active())return;" +
            "var finalUrl=new URL(r.url);if(!trusted(finalUrl))throw new Error('untrusted-redirect');" +
            "if(r.headers.get('cf-mitigated')==='challenge'||finalUrl.pathname.startsWith('/cdn-cgi/challenge-platform/')){challenge(url,'${RuTrackerPagePolicy.CLOUDFLARE}');return;}" +
            "var ct=(r.headers.get('content-type')||'').toLowerCase();if(ct&&ct.indexOf('text/html')<0&&ct.indexOf('application/xhtml+xml')<0)throw new Error('non-html');" +
            "var bytes=await r.arrayBuffer();var networkMs=now()-started;if(!active())return;var processingStarted=now();var html=decodeWindows1251(bytes);var doc=new DOMParser().parseFromString(html,'text/html');" +
            "var state=inspect(doc);if(state.searchProblem){challenge(url,state.searchProblem);return;}if(!r.ok)throw new Error('http-'+r.status);" +
            "if(finalUrl.pathname!==requested.pathname||pageQueryKey(finalUrl)!==pageQueryKey(requested))throw new Error('unexpected-page-url');" +
            "var items=extract(doc,r.url);doc=null;if(items.length===0&&!state.normalTrackerPage)throw new Error('unexpected-page');" +
            "var payload=JSON.stringify(items);var processingMs=now()-processingStarted;if(!active())return;var n=finishOne();bridge.onPageResults(runId,url,payload,n,total);if(active()&&bridge.onPageMetrics)bridge.onPageMetrics(runId,networkMs,processingMs,bytes.byteLength);" +
            "}catch(e){if(active()){var n=finishOne();stopped=true;bridge.onPageError(runId,url,String(e&&e.message||e),n,total);controllers.forEach(function(x){try{x.abort();}catch(e){}});}}finally{clearTimeout(timer);var index=controllers.indexOf(c);if(index>=0)controllers.splice(index,1);}}" +
            "async function worker(){while(active()){var i=next++;if(i>=urls.length)return;await load(urls[i]);}}" +
            "window.__ruTrackerFetchCancel=function(expectedRunId){if(expectedRunId&&expectedRunId!==runId)return;stopped=true;controllers.forEach(function(x){try{x.abort();}catch(e){}});};" +
            "if(typeof AbortController!=='function'||typeof fetch!=='function')return false;" +
            "Promise.all(Array.from({length:Math.min(${maxConcurrentRequests.coerceIn(1, 3)},urls.length)},worker)).then(function(){if(active())bridge.onComplete(runId);});return true;" +
            "})()"
    }

    private fun quoteJavascriptString(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '<' -> append("\\u003c")
                '>' -> append("\\u003e")
                '&' -> append("\\u0026")
                else -> if (char.code < 0x20) append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }
}
