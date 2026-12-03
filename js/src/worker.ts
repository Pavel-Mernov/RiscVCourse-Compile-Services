import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { compileFunction, SourceTextModule } from 'node:vm'
import { artifactLimit, type CompileResult, type Language } from './compiler'

const commonJsParameters = ['exports', 'require', 'module', '__filename', '__dirname']

function checkCommonJs(code: string): void {
  compileFunction(code.replace(/^\uFEFF/, '').replace(/^#![^\n]*/, ''), commonJsParameters)
}

function compileJavascript(code: string): CompileResult {
  try {
    checkCommonJs(code)
    return { success: true, javascript: code, moduleFormat: 'commonjs' }
  } catch (error) {
    if (!(error instanceof SyntaxError)) throw error
    try {
      new SourceTextModule(code)
      return { success: true, javascript: code, moduleFormat: 'module' }
    } catch (moduleError) {
      if (!(moduleError instanceof SyntaxError)) throw moduleError
      return { success: false, diagnostics: error.message }
    }
  }
}

function compileTypescript(code: string): CompileResult {
  const ts = require('@typescript/typescript6') as typeof import('@typescript/typescript6')
  const result = ts.transpileModule(code, {
    fileName: 'solution.cts', reportDiagnostics: true,
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.NodeNext, isolatedModules: true },
  })
  const errors = result.diagnostics?.filter(diagnostic => diagnostic.category === ts.DiagnosticCategory.Error) ?? []
  if (errors.length > 0) {
    return { success: false, diagnostics: errors.map(error => ts.flattenDiagnosticMessageText(error.messageText, '\n')).join('\n') }
  }
  try {
    checkCommonJs(result.outputText)
  } catch (error) {
    if (!(error instanceof SyntaxError)) throw error
    return { success: false, diagnostics: error.message }
  }
  return { success: true, javascript: result.outputText, moduleFormat: 'commonjs' }
}

function hasExternalImport(ast: unknown, modules: Record<string, unknown>): boolean {
  const pending = [ast]
  while (pending.length > 0) {
    const node = pending.pop()
    if (typeof node !== 'object' || node === null) continue
    const record = node as Record<string, unknown>
    if (record.kind === 'Import' && typeof record.module === 'string' &&
        !Object.hasOwn(modules, record.module)) return true
    pending.push(...Object.values(record))
  }
  return false
}

function compileJuno(code: string): CompileResult {
  // Juno 0.1.3 exposes its runtime but ships its compiler APIs as internal files.
  const runtime = require.resolve('@junoscript/juno')
  const { modules } = require('@junoscript/juno/modules') as { modules: Record<string, unknown> }
  const { parse } = require(join(runtime, '../../Lexer/parser.js')) as { parse: (code: string) => unknown }
  const { analyze } = require(join(runtime, '../../vscode-junoscript/src/language.js')) as {
    analyze: (code: string, path: string) => { diagnostics: { line: number; column: number; message: string }[] } | undefined
  }
  let ast: unknown
  try {
    ast = parse(code)
  } catch (error) {
    return { success: false, diagnostics: error instanceof Error ? error.message : 'Invalid JunoScript' }
  }
  if (hasExternalImport(ast, modules)) {
    return { success: false, diagnostics: 'Only built-in JunoScript imports are supported in a single-file solution' }
  }
  const diagnostics = analyze(code, '/tmp/solution.jn')?.diagnostics ?? []
  if (diagnostics.length > 0) {
    return { success: false, diagnostics: diagnostics.map(item => `solution.jn:${item.line}:${item.column}: ${item.message}`).join('\n') }
  }
  const javascript = `"use strict";\nconst { runBuiltModule } = require("@junoscript/juno");\n` +
    `module.exports = runBuiltModule(${JSON.stringify(code)}, __filename + ".jn");\n`
  return { success: true, javascript, moduleFormat: 'commonjs' }
}

const code = readFileSync(0, 'utf8')
const language = process.argv[2] as Language
let result = { js: compileJavascript, ts: compileTypescript, jn: compileJuno }[language](code)
if (result.success && Buffer.byteLength(result.javascript) > artifactLimit) {
  result = { success: false, diagnostics: 'Generated JavaScript exceeds 512 KiB' }
}
if (!result.success) result.diagnostics = result.diagnostics.slice(0, 8000)
process.stdout.write(JSON.stringify(result))
