// Where the CLI keeps its files, and the saved account.
//
// ZENREAD_HOME puts everything in one directory (config.json at its root, data below it).
// Otherwise: config in $XDG_CONFIG_HOME/zenread (~/.config/zenread), data in
// $XDG_DATA_HOME/zenread (~/.local/share/zenread); on Windows both under %APPDATA%\zenread.
import { randomUUID } from 'node:crypto'
import { chmod, mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'

export function paths(env = process.env) {
    if (env.ZENREAD_HOME) {
        const home = path.resolve(env.ZENREAD_HOME)
        return { configDir: home, dataDir: path.join(home, 'data') }
    }
    if (process.platform === 'win32') {
        const base = path.join(env.APPDATA || path.join(os.homedir(), 'AppData', 'Roaming'), 'zenread')
        return { configDir: base, dataDir: path.join(base, 'data') }
    }
    return {
        configDir: path.join(env.XDG_CONFIG_HOME || path.join(os.homedir(), '.config'), 'zenread'),
        dataDir: path.join(env.XDG_DATA_HOME || path.join(os.homedir(), '.local', 'share'), 'zenread'),
    }
}

/**
 * {device, account?: {url, username, password}}. The device id is created on first use and
 * kept across logins; it breaks ties between equal clocks in the sync merge.
 * ZENREAD_PASSWORD, when set, is used instead of a saved password.
 */
export async function loadConfig(env = process.env) {
    const file = path.join(paths(env).configDir, 'config.json')
    let config = {}
    try {
        config = JSON.parse(await readFile(file, 'utf8'))
    } catch (e) {
        if (e.code !== 'ENOENT' && !(e instanceof SyntaxError)) throw e
    }
    // Persisted by the next saveConfig (login), which every synced setup has gone through.
    if (typeof config.device !== 'string' || !config.device) config.device = randomUUID()
    if (config.account && env.ZENREAD_PASSWORD) config.account = { ...config.account, password: env.ZENREAD_PASSWORD }
    return config
}

/** Written with mode 0600 in a 0700 directory: the file can hold the WebDAV password. */
export async function saveConfig(config, env = process.env) {
    const dir = paths(env).configDir
    await mkdir(dir, { recursive: true, mode: 0o700 })
    const file = path.join(dir, 'config.json')
    const temp = `${file}.${process.pid}.tmp`
    await writeFile(temp, `${JSON.stringify(config, null, 2)}\n`, { mode: 0o600 })
    await chmod(temp, 0o600).catch(() => {})
    await rename(temp, file)
}

export async function removeAccount(env = process.env) {
    await updateConfig(config => { delete config.account }, env)
}

export async function removeData(env = process.env) {
    await rm(paths(env).dataDir, { recursive: true, force: true })
}

/**
 * Changes the saved config through `change(config)`. Reads the file as saved, so a password
 * from ZENREAD_PASSWORD is never written to it.
 */
export async function updateConfig(change, env = process.env) {
    const config = await loadConfig({ ...env, ZENREAD_PASSWORD: '' })
    change(config)
    await saveConfig(config, env)
    return config
}

/** Reading settings: {lines, width}; null means automatic (fit the terminal). */
export function readerSettings(config) {
    const value = v => (Number.isInteger(v) && v > 0 ? v : null)
    return { lines: value(config.reader?.lines), width: value(config.reader?.width), disguise: config.reader?.disguise === true }
}
