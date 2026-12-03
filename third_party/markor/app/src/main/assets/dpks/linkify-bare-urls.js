/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
/* Inert until the DPKS Markdown preview calls dpksLinkifyBareUrls(document.body). */
(function (scope) {
    'use strict';

    var MAX_TEXT_NODES = 20000;
    var MAX_NODE_CHARS = 200000;
    var MAX_LINKS = 1000;
    var MAX_URL_CHARS = 2048;
    var BARE_URL = /(?:https?:\/\/|www\.)[^\s<>"'`\\]+/gi;
    var EXCLUDED = 'a,code,pre,script,style,textarea,button,svg,math,kbd,[contenteditable]';

    function trimTerminalPunctuation(value) {
        while (value.length) {
            var last = value.charAt(value.length - 1);
            if (/[.,;:!?]/.test(last)) {
                value = value.slice(0, -1);
                continue;
            }
            var opener = last === ')' ? '(' : last === ']' ? '[' : last === '}' ? '{' : '';
            if (opener && value.split(last).length > value.split(opener).length) {
                value = value.slice(0, -1);
                continue;
            }
            break;
        }
        return value;
    }

    /** Pure matching step, also exercised independently of Android WebView. */
    function findBareLinks(text, limit) {
        if (typeof text !== 'string' || text.length > MAX_NODE_CHARS || limit <= 0) return [];
        var matches = [];
        var pattern = new RegExp(BARE_URL.source, 'gi');
        var match;
        while ((match = pattern.exec(text)) !== null && matches.length < limit) {
            var before = match.index === 0 ? '' : text.charAt(match.index - 1);
            // Not a partial email, filesystem path, or suffix of a larger identifier.
            if (/[\w@/\\]/.test(before)) continue;
            var visible = trimTerminalPunctuation(match[0]);
            if (!visible || visible.length > MAX_URL_CHARS) continue;
            var uri = /^www\./i.test(visible) ? 'https://' + visible : visible;
            var checked;
            try {
                checked = new URL(uri);
            } catch (ignored) {
                continue;
            }
            if ((checked.protocol !== 'https:' && checked.protocol !== 'http:')
                    || !checked.hostname || checked.username || checked.password) continue;
            if (/^www\./i.test(visible) && checked.hostname.indexOf('.', 4) < 0) continue;
            matches.push({ start: match.index, end: match.index + visible.length,
                text: visible, href: checked.href });
        }
        return matches;
    }

    function linkifyBareUrls(root) {
        if (!root || !root.ownerDocument) return 0;
        var doc = root.ownerDocument;
        var walker = doc.createTreeWalker(root, 4 /* NodeFilter.SHOW_TEXT */, null);
        var pending = [];
        var examined = 0;
        var remaining = MAX_LINKS;
        var node;
        // Collect first: replacement does not mutate the TreeWalker during iteration.
        while (remaining > 0 && examined < MAX_TEXT_NODES && (node = walker.nextNode())) {
            examined++;
            if (!node.parentNode || !node.parentElement
                    || node.parentElement.closest(EXCLUDED)) continue;
            var matches = findBareLinks(node.nodeValue, remaining);
            if (!matches.length) continue;
            pending.push({ node: node, matches: matches });
            remaining -= matches.length;
        }
        for (var i = 0; i < pending.length; i++) {
            var item = pending[i];
            if (!item.node.parentNode) continue;
            var fragment = doc.createDocumentFragment();
            var from = 0;
            var value = item.node.nodeValue;
            for (var j = 0; j < item.matches.length; j++) {
                var match = item.matches[j];
                if (from < match.start) fragment.appendChild(doc.createTextNode(
                        value.slice(from, match.start)));
                var anchor = doc.createElement('a');
                anchor.setAttribute('href', match.href);
                anchor.textContent = match.text;
                fragment.appendChild(anchor);
                from = match.end;
            }
            if (from < value.length) fragment.appendChild(doc.createTextNode(value.slice(from)));
            item.node.parentNode.replaceChild(fragment, item.node);
        }
        return MAX_LINKS - remaining;
    }

    scope.dpksLinkifyBareUrls = linkifyBareUrls;
    if (typeof module !== 'undefined' && module.exports) {
        module.exports = { findBareLinks: findBareLinks, linkifyBareUrls: linkifyBareUrls };
    }
})(typeof window !== 'undefined' ? window : this);
