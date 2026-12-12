/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
const test = require('node:test');
const assert = require('node:assert/strict');
const { findBareLinks, linkifyBareUrls } = require(
    '../third_party/markor/app/src/main/assets/dpks/linkify-bare-urls.js');

test('ordinary web addresses and www links are recognized without trailing punctuation', () => {
    const text = 'See https://example.org/a?x=1&y=2, www.example.com/path!';
    const result = findBareLinks(text, 20);
    assert.deepEqual(result.map(item => item.text), [
        'https://example.org/a?x=1&y=2', 'www.example.com/path']);
    assert.deepEqual(result.map(item => item.href), [
        'https://example.org/a?x=1&y=2', 'https://www.example.com/path']);
    assert.equal(text.slice(result[0].start, result[0].end), result[0].text);
    assert.equal(text.slice(result[1].start, result[1].end), result[1].text);
});

test('balanced parentheses survive and unmatched closers are excluded', () => {
    const text = '(https://example.org/wiki/Item_(math)), next (www.example.com/test).';
    assert.deepEqual(findBareLinks(text, 20).map(item => item.text), [
        'https://example.org/wiki/Item_(math)', 'www.example.com/test']);
});

test('invalid, credential-bearing and misleading fragments are not promoted to links', () => {
    assert.deepEqual(findBareLinks('xhttps://example.org a@www.example.com /www.example.com', 20), []);
    assert.deepEqual(findBareLinks('\\https://escaped.example', 20), []);
    assert.deepEqual(findBareLinks('https://user:pass@example.org www.local', 20), []);
    assert.deepEqual(findBareLinks('javascript:alert(1) ftp://example.com', 20), []);
    assert.deepEqual(findBareLinks('https://example.org', 0), []);
    assert.deepEqual(findBareLinks('x'.repeat(200001) + ' https://example.org', 20), []);
});

// Small, deterministic DOM substitute: validates text-node-only rendering without jsdom/network.
function makeDocument() {
    const doc = {};
    class TextNode {
        constructor(value) {
            this.nodeType = 3;
            this.nodeValue = value;
            this.parentNode = null;
            this.parentElement = null;
        }
    }
    class Element {
        constructor(name) {
            this.nodeType = 1;
            this.tagName = name.toLowerCase();
            this.ownerDocument = doc;
            this.parentNode = null;
            this.parentElement = null;
            this.children = [];
            this.attributes = {};
        }
        appendChild(node) {
            if (node.nodeType === 11) {
                for (const child of [...node.children]) this.appendChild(child);
                return node;
            }
            this.children.push(node);
            node.parentNode = this;
            node.parentElement = this.nodeType === 1 ? this : null;
            return node;
        }
        replaceChild(next, old) {
            const pos = this.children.indexOf(old);
            assert.ok(pos >= 0);
            this.children.splice(pos, 1);
            old.parentNode = null;
            old.parentElement = null;
            for (const child of next.children) {
                child.parentNode = this;
                child.parentElement = this;
            }
            this.children.splice(pos, 0, ...next.children);
        }
        closest(selector) {
            const parts = selector.split(',').map(p => p.trim());
            for (let current = this; current; current = current.parentElement) {
                if (parts.includes(current.tagName)
                        || (parts.includes('[contenteditable]') &&
                            Object.hasOwn(current.attributes, 'contenteditable'))) return current;
            }
            return null;
        }
        setAttribute(name, value) { this.attributes[name] = value; }
        set textContent(value) {
            this.children = [];
            this.appendChild(doc.createTextNode(value));
        }
        get textContent() {
            return this.children.map(node => node.nodeType === 3 ?
                node.nodeValue : node.textContent).join('');
        }
    }
    class Fragment {
        constructor() { this.nodeType = 11; this.children = []; }
        appendChild(node) { this.children.push(node); return node; }
    }
    doc.createTextNode = text => new TextNode(text);
    doc.createElement = name => new Element(name);
    doc.createDocumentFragment = () => new Fragment();
    doc.createTreeWalker = root => {
        const nodes = [];
        function visit(node) {
            if (node.nodeType === 3) nodes.push(node);
            else for (const child of node.children) visit(child);
        }
        visit(root);
        let index = 0;
        return { nextNode: () => nodes[index++] || null };
    };
    return doc;
}

test('preview linkifier creates only real anchors, preserves text and is idempotent', () => {
    const doc = makeDocument();
    const body = doc.createElement('body');
    const paragraph = doc.createElement('p');
    body.appendChild(paragraph);
    paragraph.appendChild(doc.createTextNode('Сайт https://example.org/?q=1&n=2; и www.test.org!'));
    assert.equal(linkifyBareUrls(body), 2);
    assert.equal(paragraph.textContent, 'Сайт https://example.org/?q=1&n=2; и www.test.org!');
    const anchors = paragraph.children.filter(node => node.tagName === 'a');
    assert.equal(anchors.length, 2);
    assert.deepEqual(anchors.map(node => node.attributes.href), [
        'https://example.org/?q=1&n=2', 'https://www.test.org/']);
    assert.equal(linkifyBareUrls(body), 0);
    assert.equal(paragraph.children.filter(node => node.tagName === 'a').length, 2);
});

test('existing Markdown anchors, code, HTML attributes and editables stay untouched', () => {
    const doc = makeDocument();
    const body = doc.createElement('body');
    const existing = doc.createElement('a');
    existing.setAttribute('href', 'https://already.example');
    existing.appendChild(doc.createTextNode('https://already.example'));
    body.appendChild(existing);
    for (const name of ['code', 'pre', 'script', 'style', 'textarea']) {
        const element = doc.createElement(name);
        element.appendChild(doc.createTextNode('https://not-clickable.example'));
        body.appendChild(element);
    }
    const editable = doc.createElement('span');
    editable.setAttribute('contenteditable', 'true');
    editable.appendChild(doc.createTextNode('https://not-editable.example'));
    body.appendChild(editable);
    const normal = doc.createElement('p');
    normal.setAttribute('data-url', 'https://attribute-only.example');
    normal.appendChild(doc.createTextNode('Text https://clickable.example'));
    body.appendChild(normal);
    assert.equal(linkifyBareUrls(body), 1);
    assert.equal(existing.children.length, 1);
    assert.equal(normal.attributes['data-url'], 'https://attribute-only.example');
    assert.equal(normal.children.filter(node => node.tagName === 'a').length, 1);
});
