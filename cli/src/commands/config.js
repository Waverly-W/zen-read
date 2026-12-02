// `zenread config [lines|width|disguise] [value]`: reading settings, kept in config.json.
import { loadConfig, readerSettings, updateConfig } from '../config.js'

export const LIMITS = { lines: [1, 500], width: [20, 400] }
const SWITCHES = ['disguise']
const SWITCH_VALUES = { on: true, off: false, true: true, false: false, yes: true, no: false }

export async function configure(ctx, [key, value]) {
    const { t } = ctx
    if (!key) {
        ctx.out(t.config.show(readerSettings(await loadConfig(ctx.env))))
        return 0
    }
    if (!(key in LIMITS) && !SWITCHES.includes(key)) {
        ctx.err(t.config.unknownKey(key))
        return 2
    }
    if (value === undefined) {
        const current = readerSettings(await loadConfig(ctx.env))[key]
        ctx.out(typeof current === 'boolean' ? (current ? 'on' : 'off') : String(current ?? 'auto'))
        return 0
    }
    let parsed = null
    if (SWITCHES.includes(key)) {
        parsed = Object.hasOwn(SWITCH_VALUES, value.toLowerCase()) ? SWITCH_VALUES[value.toLowerCase()] : undefined
        if (parsed === undefined) {
            ctx.err(t.config.invalidSwitch(key))
            return 2
        }
    } else if (value !== 'auto') {
        const [min, max] = LIMITS[key]
        parsed = /^\d+$/.test(value) ? Number(value) : NaN
        if (!(parsed >= min && parsed <= max)) {
            ctx.err(t.config.invalid(key, min, max))
            return 2
        }
    }
    await updateConfig(config => {
        config.reader = { ...(config.reader ?? {}), [key]: parsed }
    }, ctx.env)
    ctx.out(t.config.saved(key, parsed))
    return 0
}
