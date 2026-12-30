package com.codeatlas.ui;

/**
 * The style sheet of the explorer.
 *
 * <p>Every color is a variable in {@link #LIGHT} or {@link #DARK}. {@code StyleTest}
 * calculates the contrast of each pair that a page uses, so a new color cannot go
 * below WCAG AA unseen. Fonts come from the operating system.
 */
final class Style {

    private Style() {
    }

    /** {@code line} only decorates. {@code edge} is the border of a control and needs more contrast. */
    static final String LIGHT = """
            --bg:#f9f9fd;--bar:#ffffff;--side:#f3f3f8;--surface:#ffffff;--fg:#1a1c1f;--muted:#42474f;
            --line:#c2c7d0;--edge:#6b7078;--link:#003660;--select:#d2e4ff;--select-fg:#1a1c1f;
            --warn:#fff1dc;--warn-fg:#5c3200;--warn-edge:#9a5b00;""";

    static final String DARK = """
            --bg:#111317;--bar:#0c0e11;--side:#1a1c1f;--surface:#0c0e11;--fg:#e2e2e6;--muted:#c2c7d0;
            --line:#42474f;--edge:#8c919a;--link:#a0caff;--select:#184976;--select-fg:#ffffff;
            --warn:#5a320e;--warn-fg:#ffffff;--warn-edge:#fde047;""";

    /**
     * Light is the default and the media query handles Auto on a dark system. An explicit
     * choice wins in both directions.
     */
    static final String CSS = ":root{" + LIGHT + "}"
            + "@media(prefers-color-scheme:dark){:root{" + DARK + "}}"
            + ":root[data-theme=\"light\"]{" + LIGHT + "}"
            + ":root[data-theme=\"dark\"]{" + DARK + "}" + """

            *{box-sizing:border-box;}
            html{color-scheme:light dark;scroll-padding-top:4.5rem;}
            :root[data-theme="light"]{color-scheme:light;}
            :root[data-theme="dark"]{color-scheme:dark;}
            body{margin:0;min-height:100vh;display:flex;flex-direction:column;background:var(--bg);color:var(--fg);
             font:1rem/1.5 system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;}
            code,.loc{font-family:ui-monospace,Consolas,SFMono-Regular,Menlo,monospace;}
            a{color:var(--link);text-underline-offset:.25em;}
            a:focus-visible,input:focus-visible,select:focus-visible,button:focus-visible,summary:focus-visible,[tabindex]:focus-visible{
             outline:3px solid var(--link);outline-offset:2px;}
            main:focus,main:focus-visible,aside:focus,aside:focus-visible{outline:none;}
            .icon{width:1.25rem;height:1.25rem;flex:none;fill:none;stroke:currentColor;stroke-width:1.6;
             stroke-linecap:round;stroke-linejoin:round;}
            .skip{position:absolute;left:-100rem;}
            .skip:focus{left:.5rem;top:.5rem;z-index:9;padding:.5rem .75rem;background:var(--bar);}

            header{position:sticky;top:0;z-index:5;display:flex;align-items:center;gap:1rem;min-height:3.5rem;
             padding:.5rem 1rem;background:var(--bar);border-bottom:1px solid var(--line);}
            .brand{display:flex;align-items:center;gap:.5rem;font-weight:700;color:var(--fg);text-decoration:none;}
            .brand .icon{color:var(--link);}
            .repo{font-family:ui-monospace,Consolas,Menlo,monospace;font-size:.9rem;overflow-wrap:anywhere;}
            .repo::before{content:"/";color:var(--muted);margin-right:.75rem;}
            .search{display:flex;flex:1;max-width:36rem;margin:0 auto;border:1px solid var(--edge);border-radius:4px;
             background:var(--surface);}
            .search input{flex:1;min-width:0;padding:.45rem .75rem;border:0;background:none;color:var(--fg);font:inherit;
             font-size:.9rem;}
            .search button{display:flex;align-items:center;gap:.4rem;padding:.45rem .9rem;border:0;
             border-left:1px solid var(--line);background:none;color:var(--link);font:inherit;font-size:.9rem;
             font-weight:600;cursor:pointer;}
            ::placeholder{color:var(--muted);opacity:1;}
            .choice{display:flex;border:1px solid var(--edge);border-radius:4px;flex:none;}
            .choice a{padding:.25rem .6rem;font-size:.85rem;color:var(--fg);text-decoration:none;}
            .choice a+a{border-left:1px solid var(--edge);}
            .choice a:hover{text-decoration:underline;}
            .choice .on{background:var(--select);color:var(--select-fg);font-weight:700;text-decoration:underline;}
            .menu-link,.menu-close{display:none;}

            .frame{flex:1;display:flex;align-items:stretch;}
            aside{position:sticky;top:3.5rem;align-self:flex-start;height:calc(100vh - 3.5rem);overflow-y:auto;
             width:14rem;flex:none;display:flex;flex-direction:column;padding:1rem;background:var(--side);
             border-right:1px solid var(--line);}
            nav ul{list-style:none;margin:0;padding:0;}
            nav li{margin:0 0 .25rem;}
            nav a{display:flex;align-items:center;gap:.6rem;padding:.4rem .6rem;border-left:4px solid transparent;
             border-radius:4px;color:var(--fg);font-size:.95rem;font-weight:600;text-decoration:none;}
            nav a:hover{text-decoration:underline;}
            nav a[aria-current]{background:var(--select);color:var(--select-fg);border-left-color:var(--link);}
            .settings{margin-top:auto;padding-top:1rem;font-size:.9rem;}
            .settings p{margin:0 0 .35rem;font-weight:600;}
            .settings .choice{display:inline-flex;flex-wrap:wrap;}
            .about-scan{margin:0;padding-top:1rem;color:var(--muted);font-size:.85rem;overflow-wrap:anywhere;}
            main{flex:1;min-width:0;padding:1.5rem 2rem 3rem;}
            main>*{max-width:60rem;}
            main>:is(.graph-shell,.map){max-width:none;}

            h1{font-size:1.5rem;line-height:1.3;margin:0 0 1rem;overflow-wrap:anywhere;}
            h2{font-size:1.15rem;margin:2rem 0 .6rem;}
            h3{font-size:1rem;margin:1.25rem 0 .5rem;}
            .meta{color:var(--muted);font-size:.9rem;margin:.4rem 0;}
            .loc{color:var(--muted);font-size:.85rem;overflow-wrap:anywhere;}
            .empty{color:var(--muted);}
            .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(10rem,1fr));gap:1rem;}
            .stat,.card{background:var(--surface);border:1px solid var(--line);border-radius:4px;padding:.9rem 1rem;}
            .card{margin:.75rem 0;}
            .stat b{display:block;font-size:1.35rem;}
            .stat span{color:var(--muted);font-size:.9rem;}
            .card input,.card select,.filter{padding:.45rem .65rem;margin:.2rem 0;border:1px solid var(--edge);border-radius:4px;
             background:var(--surface);color:var(--fg);font:inherit;font-size:.9rem;max-width:100%;}
            .card button,.graph-toolbar button{padding:.45rem .9rem;border:1px solid var(--edge);border-radius:4px;
             background:var(--surface);color:var(--link);font:inherit;font-size:.9rem;font-weight:600;cursor:pointer;}
            .filter{width:22rem;margin:.6rem 0;}
            .is-hidden{display:none !important;}
            .chip{display:inline-block;padding:0 .4rem;margin-right:.35rem;border:1px solid var(--line);border-radius:3px;
             background:var(--side);color:var(--fg);font-size:.8rem;font-weight:600;overflow-wrap:normal;white-space:nowrap;}

            .status{display:flex;gap:.75rem;padding:.75rem 1rem;background:var(--surface);
             border:1px solid var(--line);border-left:4px solid var(--link);border-radius:4px;overflow-wrap:anywhere;}
            .status p{margin:0;}
            .status .meta{margin-top:.25rem;}
            .status.attention{background:var(--warn);color:var(--warn-fg);border-color:var(--warn-edge);}
            .status.attention .meta{color:var(--warn-fg);}
            main>.status,main>.start{max-width:80rem;}
            main>.start{display:grid;grid-template-columns:minmax(0,1fr) 20rem;gap:0 2rem;}
            .start h2{margin-top:1.5rem;}
            .beside{padding-top:1.5rem;font-size:.95rem;}
            .beside .card{margin:0 0 1rem;overflow-wrap:anywhere;}
            .beside .card h2{margin:0 0 .5rem;font-size:1rem;}
            .steps{list-style:none;margin:0;padding:0;}
            .steps li{display:flex;gap:.9rem;margin:0;padding:.7rem 0;border-top:1px solid var(--line);}
            .steps li::before{content:attr(value);flex:none;min-width:1.9rem;height:1.9rem;padding:0 .3rem;
             border:1px solid var(--edge);border-radius:4px;text-align:center;line-height:1.8rem;font-weight:700;
             font-size:.9rem;letter-spacing:0;}
            .steps p{margin:.1rem 0;}
            .what{font-weight:600;}
            .position{display:flex;flex-wrap:wrap;gap:.35rem 1.5rem;margin:0 0 1.25rem;padding-bottom:.75rem;
             border-bottom:1px solid var(--line);font-size:.95rem;}
            .plain{list-style:none;padding:0;}
            .plain li{padding:.3rem 0;}
            .plain .meta{margin-left:.35rem;}
            td.line{white-space:nowrap;overflow-wrap:normal;}
            .uses>li{padding:.6rem 0;border-top:1px solid var(--line);}
            .uses ul{margin:.2rem 0 0;}
            .uses li li{padding:0;font-size:.95rem;}
            .path{display:inline-block;padding:.4rem .6rem;background:var(--side);border:1px solid var(--line);
             border-radius:4px;overflow-wrap:anywhere;}
            summary{cursor:pointer;color:var(--link);font-weight:600;padding:.4rem 0;}
            .more{border-top:1px solid var(--line);}
            dl{display:grid;grid-template-columns:auto 1fr;gap:.25rem .9rem;margin:.6rem 0;}
            dt{color:var(--muted);}
            dd{margin:0;}

            table{border-collapse:collapse;width:100%;background:var(--surface);border:1px solid var(--line);}
            th,td{text-align:left;vertical-align:top;padding:.5rem .8rem;border-bottom:1px solid var(--line);
             font-size:.92rem;overflow-wrap:anywhere;}
            th{font-weight:600;overflow-wrap:normal;}
            .short{width:auto;min-width:20rem;}
            .short td{text-align:right;}
            .graphs{display:inline-flex;flex-wrap:wrap;margin-bottom:.5rem;}
            .card label{display:inline-block;margin-right:.6rem;}
            thead th{background:var(--side);}
            ul,ol{margin:.3rem 0;padding-left:1.25rem;}
            p{overflow-wrap:anywhere;}
            li{margin:.3rem 0;overflow-wrap:anywhere;}

            .graph-shell{background:var(--surface);border:1px solid var(--line);border-radius:4px;margin:.75rem 0;}
            .graph-shell:not(.live) .graph-toolbar{display:none;}
            .graph-toolbar{display:flex;gap:.4rem;padding:.5rem;border-bottom:1px solid var(--line);}
            .graph-stage{height:min(68vh,46rem);min-height:20rem;overflow:auto;
             background:#ffffff;color:#1a1a1a;}
            .live .graph-stage{overflow:hidden;touch-action:none;cursor:grab;}
            .live .graph-stage:active{cursor:grabbing;}
            .graph-stage svg{display:block;}
            .live .graph-stage svg{width:100%;height:100%;}
            .map{overflow:auto;margin:1rem 0;background:var(--surface);border:1px solid var(--line);border-radius:4px;}
            .map svg{display:block;margin:0 auto;letter-spacing:0;word-spacing:0;}
            .map rect{fill:var(--side);stroke:var(--edge);}
            .map text{fill:var(--link);font-size:14px;font-weight:600;}
            .map .detail{fill:var(--muted);font-size:12px;font-weight:400;}
            .map .map-title{fill:var(--fg);}
            .map a:is(:hover,:focus-visible) rect{stroke:var(--link);stroke-width:3;}
            .map a:focus-visible{outline:none;}
            .map a:is(:hover,:focus-visible) text{text-decoration:underline;}
            .map .selected rect{fill:var(--select);stroke:var(--link);stroke-width:3;}
            .map .selected text{fill:var(--select-fg);}
            .map .arrow{fill:none;stroke:var(--edge);marker-end:url(#arrow);}
            .map #arrow path{fill:var(--edge);}
            .map #arrow-on path{fill:var(--link);}
            .map svg:has(a:is(:hover,:focus-visible)) .arrow{opacity:.35;}
            .trail{margin:0 0 .75rem;overflow-wrap:anywhere;}
            .trail a{display:inline;padding:0;border:0;color:var(--link);font-weight:400;text-decoration:underline;}
            footer{padding:.9rem 1rem;border-top:1px solid var(--line);color:var(--muted);font-size:.85rem;}

            :root[data-spacing="wide"] body{line-height:1.8;letter-spacing:.08em;word-spacing:.28em;}
            :root[data-spacing="wide"] :is(input,button,select){letter-spacing:inherit;word-spacing:inherit;}
            :root[data-spacing="wide"] :is(p,li){margin-bottom:.8em;}
            :root[data-spacing="wide"] aside{width:17rem;}
            :root[data-spacing="wide"] .graph-stage{letter-spacing:0;word-spacing:0;}

            @media(max-width:64rem){.search{max-width:none;}main>.start{display:block;}}
            @media(max-width:48rem){
             header{position:static;flex-wrap:wrap;gap:.5rem .75rem;}
             html{scroll-padding-top:0;}
             .search,header .choice,aside{display:none;}
             .menu-link{display:flex;align-items:center;gap:.4rem;margin-left:auto;padding:.25rem .5rem;}
             .frame{flex-direction:column;}
             :root aside:target{display:block;position:static;height:auto;align-self:auto;scroll-margin-top:12rem;width:auto;border-right:0;border-bottom:1px solid var(--line);}
             aside:target .menu-close{display:inline-block;padding:.4rem 0;}
             body:has(#menu:target) .search{display:flex;order:3;flex-basis:100%;}
             body:has(#menu:target) header .choice{display:flex;order:4;}
             main{padding:1rem;}
             th,td{padding:.4rem .5rem;}
            }
            @media(forced-colors:active){nav a[aria-current],.choice .on{outline:2px solid Highlight;}}
            """;
}
