package com.codeatlas.ui;

import com.codeatlas.model.SafeText;
import com.codeatlas.tools.FileRole;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * HTML rendering for the explorer: escaping, links, styling and the page shell.
 *
 * <p><b>Everything rendered here is untrusted.</b> Entity names, file paths,
 * attribute values and SQL identifiers all come from scanned repositories, so every
 * value is escaped on the way out — for text and for attribute contexts — and URL
 * parameters are encoded. The explorer never echoes a raw value into markup.
 *
 * <p>The page is self-contained: the CSS and the script are inline, and nothing is
 * ever fetched from a CDN or any other host, so the explorer works with no network
 * at all. The script is authorised by a per-response nonce rather than a blanket
 * {@code 'unsafe-inline'}, and it is strictly progressive enhancement: search,
 * navigation and the settings all work with JavaScript disabled.
 */
final class Html {

    private Html() {
    }

    /** Escapes text for element content and quoted attribute values alike. */
    static String esc(String s) {
        if (s == null) {
            return "";
        }
        s = SafeText.block(s);
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    static String urlEncode(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    /** A link to an entity. A file has a page of its own. */
    static String entityLink(String stableId, String label) {
        if (stableId.startsWith("file:")) {
            return fileLink(stableId.substring("file:".length()), label);
        }
        return "<a href=\"/entity?id=" + urlEncode(stableId) + "\">" + esc(label) + "</a>";
    }

    static String fileLink(String path, String label) {
        return "<a href=\"/file?path=" + urlEncode(path) + "\">" + esc(label) + "</a>";
    }

    static String link(String href, String label) {
        return "<a href=\"" + esc(href) + "\">" + esc(label) + "</a>";
    }

    /** One entry of the side menu, with the paths of all pages that belong to it. */
    private record MenuItem(String href, Icon icon, String label, List<String> paths) {
    }

    private static final List<MenuItem> MENU = List.of(
            new MenuItem("/", Icon.START, "Start here", List.of("/")),
            new MenuItem("/overview", Icon.OVERVIEW, "Overview", List.of("/overview")),
            new MenuItem("/search", Icon.EXPLORE, "Explore", List.of("/search", "/file", "/entity", "/lineage")),
            new MenuItem("/map", Icon.MAP, "Map", List.of("/map")),
            new MenuItem("/graph?type=architecture", Icon.GRAPH, "Graph", List.of("/graph")),
            new MenuItem("/complexity", Icon.COMPLEXITY, "Complexity", List.of("/complexity")),
            new MenuItem("/dead-code", Icon.DEAD_CODE, "Dead code", List.of("/dead-code")),
            new MenuItem("/unresolved", Icon.UNRESOLVED, "Unresolved", List.of("/unresolved")));

    /**
     * The full page: header, menu and content. In a narrow window the header shows only the
     * names and a link that opens the menu. The link needs no JavaScript.
     */
    static String page(String title, String repository, String scanId, String body, View view) {
        return page(title, repository, scanId, body, 0, view);
    }

    /** @param reloadSeconds after how many seconds the browser loads the page again, or 0 for never */
    static String page(String title, String repository, String scanId, String body, int reloadSeconds, View view) {
        return "<!DOCTYPE html>\n<html lang=\"en\"" + view.theme().htmlAttribute()
                + view.spacing().htmlAttribute() + "><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + (reloadSeconds > 0 ? "<meta http-equiv=\"refresh\" content=\"" + reloadSeconds + "\">" : "")
                + "<title>" + esc(title) + " · Code Atlas</title><style>" + Style.CSS + "</style></head><body>"
                + "<a class=\"skip\" href=\"#content\">Skip to the content</a>"
                + "<header><a class=\"brand\" href=\"/\">" + Icon.ATLAS.svg() + "Code Atlas</a>"
                + "<span class=\"repo\">" + esc(repository) + "</span><span class=\"chip\">Read-only</span>"
                + "<form class=\"search\" action=\"/search\" method=\"get\" role=\"search\">"
                + "<input id=\"q\" type=\"search\" name=\"q\" placeholder=\"Search files, classes, functions\" "
                + "aria-label=\"Search entities\" autocomplete=\"off\">"
                + "<button type=\"submit\">" + Icon.SEARCH.svg() + "Search</button>"
                + "</form>"
                + themeSwitcher(view)
                + "<a class=\"menu-link\" href=\"#menu\">" + Icon.MENU.svg() + "Menu</a>"
                + "</header><div class=\"frame\"><aside id=\"menu\" tabindex=\"-1\">"
                + menu(view) + spacingSwitcher(view)
                + "<p class=\"about-scan\">Read-only view of " + esc(scanId) + ". Nothing leaves this computer.</p>"
                + "<a class=\"menu-close\" href=\"#content\">Close the menu</a>"
                + "</aside><main id=\"content\" tabindex=\"-1\">" + body + "</main></div>"
                + "<footer>Every finding comes from the saved scan. If a link is missing here, "
                + "it can still exist in the code.</footer>"
                + script(view) + "</body></html>";
    }

    private static String menu(View view) {
        int query = view.url().indexOf('?');
        String path = query < 0 ? view.url() : view.url().substring(0, query);
        StringBuilder b = new StringBuilder("<nav aria-label=\"Pages\"><ul>");
        for (MenuItem item : MENU) {
            b.append("<li><a href=\"").append(esc(item.href())).append('"')
                    .append(item.paths().contains(path) ? " aria-current=\"page\"" : "").append('>')
                    .append(item.icon().svg()).append(esc(item.label())).append("</a></li>");
        }
        return b.append("</ul></nav>").toString();
    }

    /**
     * The theme and the spacing are ordinary links, so the server changes them without
     * JavaScript. The script only makes a change of the theme visible at once.
     */
    private static String themeSwitcher(View view) {
        StringBuilder b = new StringBuilder("<div class=\"choice\" role=\"group\" aria-label=\"Color theme\">");
        for (Theme t : Theme.values()) {
            b.append(choice("theme", t.id(), label(t), t == view.theme(), view));
        }
        return b.append("</div>").toString();
    }

    private static String spacingSwitcher(View view) {
        StringBuilder b = new StringBuilder("<div class=\"settings\"><p id=\"spacing\">Text spacing</p>"
                + "<div class=\"choice\" role=\"group\" aria-labelledby=\"spacing\">");
        for (Spacing s : Spacing.values()) {
            b.append(choice("spacing", s.id(), s.label(), s == view.spacing(), view));
        }
        return b.append("</div></div>").toString();
    }

    private static String choice(String setting, String value, String label, boolean on, View view) {
        return "<a" + (on ? " class=\"on\" aria-current=\"true\"" : "")
                + " data-" + setting + "-set=\"" + value + "\" href=\"/" + setting + "?set=" + value
                + "&amp;next=" + urlEncode(view.url()) + "\">" + esc(label) + "</a>";
    }

    private static String label(Theme t) {
        return switch (t) {
            case AUTO -> "Auto";
            case LIGHT -> "Light";
            case DARK -> "Dark";
        };
    }

    /** The kind of an entity in plain words, for example "database object". */
    static String word(String kind) {
        return kind.equals("ANNOTATION") ? "annotation type" : kind.equals("NAMESPACE") ? "Python module" : kind.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static String chip(String text) {
        return "<span class=\"chip\">" + esc(text) + "</span>";
    }

    /** A place such as "src/a.py:12", as a link to the page of the file. */
    static String place(String location) {
        if (location.isBlank() || location.equals("unknown")) {
            return "<span class=\"loc\">unknown</span>";
        }
        return "<span class=\"loc\">" + fileLink(fileOf(location), location) + "</span>";
    }

    /** The file of a place such as "src/a.py:12", or "". */
    static String fileOf(String location) {
        return location.equals("unknown") ? "" : location.replaceFirst(":\\d+(-\\d+)?$", "");
    }

    /** The first line of a place such as "src/a.py:12-20", or "". */
    static String lineOf(String location) {
        String line = location.substring(fileOf(location).length()).replaceFirst("^:", "").replaceFirst("-.*", "");
        return line.chars().allMatch(Character::isDigit) ? line : "";
    }

    /** Says in words that a file is not source code of the product. */
    static String role(String path) {
        String role = FileRole.isTest(path) ? "test" : FileRole.isExample(path) ? "example"
                : FileRole.isDocs(path) ? "docs" : "";
        return role.isEmpty() ? "" : " <span class=\"chip\">" + role + "</span>";
    }

    static String row(String key, String valueHtml) {
        return "<tr><th scope=\"row\">" + esc(key) + "</th><td>" + valueHtml + "</td></tr>";
    }

    static String empty(String message) {
        return "<p class=\"empty\">" + esc(message) + "</p>";
    }

    /**
     * A client-side filter box for a long list. Without JavaScript it is simply
     * hidden, and the full list below it is still fully usable.
     */
    static String filterBox(String target, String placeholder) {
        return "<input class=\"filter\" type=\"search\" data-filter=\"" + esc(target) + "\" "
                + "placeholder=\"" + esc(placeholder) + "\" aria-label=\"" + esc(placeholder)
                + "\" autocomplete=\"off\" hidden>";
    }

    /**
     * Progressive enhancement only. Everything below has a working no-script
     * fallback: the theme links navigate, the filter box stays hidden, and search is
     * an ordinary form submit.
     */
    private static String script(View view) {
        return "<script nonce=\"" + esc(view.nonce()) + "\">(function(){"
                // "/" focuses search, Escape leaves it. Ignored while typing elsewhere.
                + "document.addEventListener('keydown',function(e){"
                + "var t=e.target||{},tag=(t.tagName||'').toLowerCase();"
                + "if(e.key==='/'&&tag!=='input'&&tag!=='textarea'){var q=document.getElementById('q');"
                + "if(q){e.preventDefault();q.focus();q.select();}}"
                + "else if(e.key==='Escape'&&tag==='input'){t.blur();}});"
                // Instant theme switch: set the attribute now, and let the link's own
                // request persist the choice in the cookie for the next page.
                + "document.querySelectorAll('[data-theme-set]').forEach(function(a){"
                + "a.addEventListener('click',function(){var v=a.getAttribute('data-theme-set');"
                + "if(v==='auto'){document.documentElement.removeAttribute('data-theme');}"
                + "else{document.documentElement.setAttribute('data-theme',v);}});});"
                // Reveal the filter boxes and narrow rows/items as you type.
                + "document.querySelectorAll('[data-filter]').forEach(function(box){"
                + "box.hidden=false;"
                + "box.addEventListener('input',function(){"
                + "var needle=box.value.toLowerCase();"
                + "var scope=document.getElementById(box.getAttribute('data-filter'));"
                + "if(!scope){return;}"
                + "var rows=scope.querySelectorAll('tbody tr, li');"
                + "var shown=0;"
                + "rows.forEach(function(r){"
                + "var hit=r.textContent.toLowerCase().indexOf(needle)!==-1;"
                + "r.classList.toggle('is-hidden',!hit);if(hit){shown++;}});"
                + "var note=document.getElementById(box.getAttribute('data-filter')+'-count');"
                + "if(note){note.textContent=shown+' shown';}"
                + "});});"
                // Graph pages keep the exported SVG static, then move its viewBox in
                // the explorer for pan/zoom. Without JS the page shows the same SVG
                // in full size, with scroll bars and without the buttons.
                + "document.querySelectorAll('[data-graph-viewer]').forEach(function(viewer){"
                + "var stage=viewer.querySelector('.graph-stage'),svg=viewer.querySelector('svg');"
                + "if(!stage||!svg){return;}viewer.classList.add('live');"
                + "if(!svg.getAttribute('viewBox')){"
                + "var w=parseFloat(svg.getAttribute('width'))||stage.clientWidth||800;"
                + "var h=parseFloat(svg.getAttribute('height'))||stage.clientHeight||500;"
                + "svg.setAttribute('viewBox','0 0 '+w+' '+h);}"
                + "var home=readBox(),drag=null;"
                + "function readBox(){var p=(svg.getAttribute('viewBox')||'0 0 1 1').trim().split(/[ ,]+/).map(Number);"
                + "return {x:p[0]||0,y:p[1]||0,w:p[2]||1,h:p[3]||1};}"
                + "function writeBox(b){svg.setAttribute('viewBox',[b.x,b.y,b.w,b.h].join(' '));}"
                + "function point(e){var r=svg.getBoundingClientRect(),b=readBox();"
                + "return {x:b.x+((e.clientX-r.left)/Math.max(1,r.width))*b.w,"
                + "y:b.y+((e.clientY-r.top)/Math.max(1,r.height))*b.h};}"
                + "function zoom(f,c){var b=readBox(),p=c||{x:b.x+b.w/2,y:b.y+b.h/2},nw=b.w*f,nh=b.h*f;"
                + "writeBox({x:p.x-(p.x-b.x)*f,y:p.y-(p.y-b.y)*f,w:nw,h:nh});}"
                + "viewer.querySelectorAll('[data-graph-action]').forEach(function(btn){"
                + "btn.addEventListener('click',function(){var a=btn.getAttribute('data-graph-action');"
                + "if(a==='zoom-in'){zoom(.8);}else if(a==='zoom-out'){zoom(1.25);}else{writeBox(home);}});});"
                + "stage.addEventListener('wheel',function(e){e.preventDefault();zoom(e.deltaY<0 ? .85 : 1.18,point(e));},"
                + "{passive:false});"
                + "stage.addEventListener('pointerdown',function(e){stage.setPointerCapture(e.pointerId);"
                + "drag={x:e.clientX,y:e.clientY,b:readBox()};});"
                + "stage.addEventListener('pointermove',function(e){if(!drag){return;}"
                + "var r=svg.getBoundingClientRect(),dx=(e.clientX-drag.x)/Math.max(1,r.width)*drag.b.w,"
                + "dy=(e.clientY-drag.y)/Math.max(1,r.height)*drag.b.h;"
                + "writeBox({x:drag.b.x-dx,y:drag.b.y-dy,w:drag.b.w,h:drag.b.h});});"
                + "stage.addEventListener('pointerup',function(){drag=null;});"
                + "stage.addEventListener('pointercancel',function(){drag=null;});"
                + "stage.addEventListener('keydown',function(e){var b=readBox(),step=e.shiftKey ? .18 : .08;"
                + "if(e.key==='+'||e.key==='='){zoom(.85);e.preventDefault();}"
                + "else if(e.key==='-'||e.key==='_'){zoom(1.18);e.preventDefault();}"
                + "else if(e.key==='0'){writeBox(home);e.preventDefault();}"
                + "else if(e.key==='ArrowLeft'){b.x-=b.w*step;writeBox(b);e.preventDefault();}"
                + "else if(e.key==='ArrowRight'){b.x+=b.w*step;writeBox(b);e.preventDefault();}"
                + "else if(e.key==='ArrowUp'){b.y-=b.h*step;writeBox(b);e.preventDefault();}"
                + "else if(e.key==='ArrowDown'){b.y+=b.h*step;writeBox(b);e.preventDefault();}});"
                + "});"
                + "})();</script>";
    }
}
