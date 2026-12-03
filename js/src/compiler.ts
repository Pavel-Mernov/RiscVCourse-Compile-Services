import { execFile } from 'node:child_process'
import { join } from 'node:path'

export const sourceLimit = 64 * 1024
export const artifactLimit = 512 * 1024
export type Language = 'js' | 'ts' | 'jn'

export type CompileResult =
  | { success: true; javascript: string; moduleFormat: 'commonjs' | 'module' }
  | { success: false; diagnostics: string }

export class WorkerTimeout extends Error {}

export function compile(language: Language, code: string, timeout: number, signal: AbortSignal): Promise<CompileResult> {
  return new Promise((resolve, reject) => {
    const worker = execFile(process.execPath, [
      '--max-old-space-size=112', '--experimental-vm-modules',
      join(__dirname, 'worker.js'), language,
    ], {
      timeout, signal, killSignal: 'SIGKILL', maxBuffer: 4 * 1024 * 1024,
      env: { LANG: 'C', NODE_NO_WARNINGS: '1' },
    }, (error, stdout) => {
      if (error) {
        reject(error.killed && !signal.aborted ? new WorkerTimeout() : error)
        return
      }
      try {
        resolve(JSON.parse(stdout) as CompileResult)
      } catch (error) {
        reject(error)
      }
    })
    worker.stdin?.on('error', () => { /* Worker exit is handled by execFile. */ })
    worker.stdin?.end(code)
  })
}
