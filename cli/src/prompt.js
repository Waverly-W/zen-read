// Interactive input: a plain line, or a password typed without echo.
import { createInterface } from 'node:readline/promises'

export async function ask(question, { input = process.stdin, output = process.stderr } = {}) {
    const rl = createInterface({ input, output, terminal: !!input.isTTY })
    try {
        return (await rl.question(question)).trim()
    } finally {
        rl.close()
    }
}

/** Reads a password from a TTY without echoing it. Ctrl-C exits with status 130. */
export function askHidden(question, { input = process.stdin, output = process.stderr } = {}) {
    return new Promise((resolve, reject) => {
        if (!input.isTTY || typeof input.setRawMode !== 'function') {
            reject(new Error('not a terminal'))
            return
        }
        output.write(question)
        let value = ''
        const wasRaw = input.isRaw
        const done = () => {
            input.setRawMode(wasRaw)
            input.pause()
            input.off('data', onData)
            output.write('\n')
        }
        const onData = chunk => {
            for (const char of String(chunk)) {
                switch (char) {
                    case '\r':
                    case '\n':
                    case '\u0004': // Ctrl-D
                        done()
                        resolve(value)
                        return
                    case '\u0003': // Ctrl-C
                        done()
                        process.exit(130)
                        return
                    case '\u007f':
                    case '\b':
                        value = [...value].slice(0, -1).join('')
                        break
                    default:
                        if (char >= ' ') value += char
                }
            }
        }
        input.setEncoding('utf8')
        input.setRawMode(true)
        input.resume()
        input.on('data', onData)
    })
}
