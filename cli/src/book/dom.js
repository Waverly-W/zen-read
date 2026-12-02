// The browser globals foliate-js expects, from jsdom. Loaded only by the reader, so that
// `sync` and `ls` stay fast.
import { JSDOM } from 'jsdom'

let installed = false

// CSS.escape (CSSOM spec algorithm); jsdom does not provide it.
function cssEscape(value) {
    const string = String(value)
    let result = ''
    for (let i = 0; i < string.length; i++) {
        const code = string.charCodeAt(i)
        if (code === 0) result += '�'
        else if ((code >= 0x1 && code <= 0x1f) || code === 0x7f ||
            (i === 0 && code >= 0x30 && code <= 0x39) ||
            (i === 1 && code >= 0x30 && code <= 0x39 && string.charCodeAt(0) === 0x2d)) result += `\\${code.toString(16)} `
        else if (i === 0 && string.length === 1 && code === 0x2d) result += `\\${string[i]}`
        else if (code >= 0x80 || code === 0x2d || code === 0x5f || (code >= 0x30 && code <= 0x39) ||
            (code >= 0x41 && code <= 0x5a) || (code >= 0x61 && code <= 0x7a)) result += string[i]
        else result += `\\${string[i]}`
    }
    return result
}

export function installDom() {
    if (installed) return
    installed = true
    const { window } = new JSDOM('<!DOCTYPE html><html><head></head><body></body></html>')
    globalThis.window = window
    for (const name of ['document', 'DOMParser', 'XMLSerializer', 'Node', 'NodeFilter', 'Range', 'Element', 'HTMLElement']) {
        if (!(name in globalThis)) globalThis[name] = window[name]
    }
    globalThis.CSS = { ...(window.CSS ?? {}), escape: window.CSS?.escape ?? cssEscape }
}
