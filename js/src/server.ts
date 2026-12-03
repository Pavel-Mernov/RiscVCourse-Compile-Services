import * as grpc from '@grpc/grpc-js'
import { loadSync } from '@grpc/proto-loader'
import express from 'express'
import { join } from 'node:path'
import { artifactLimit, compile, sourceLimit, WorkerTimeout, type CompileResult, type Language } from './compiler'
import { runRequest } from './runner'

interface CompileRequest { language?: number; code?: string; timeoutMs?: number }

const languages = new Map<number, Language>([[1, 'js'], [2, 'ts'], [3, 'jn']])
let busy = false

const compileRequest: grpc.handleUnaryCall<CompileRequest, CompileResult> = (call, callback) => {
  const { language, code, timeoutMs = 25_000 } = call.request
  const selected = language === undefined ? undefined : languages.get(language)
  if (!selected || !code?.trim() || Buffer.byteLength(code) > sourceLimit || timeoutMs < 1 || timeoutMs > 60_000) {
    callback({ code: grpc.status.INVALID_ARGUMENT, message: 'Select a language and submit 1–65536 bytes with a timeout of 1–60000 ms' })
    return
  }
  if (busy) {
    callback({ code: grpc.status.RESOURCE_EXHAUSTED, message: 'Compiler busy' })
    return
  }

  const abort = new AbortController()
  const cancel = () => abort.abort()
  call.once('cancelled', cancel)
  if (call.cancelled) cancel()
  busy = true
  void compile(selected, code, timeoutMs, abort.signal).then(result => {
    if (!abort.signal.aborted) callback(null, result)
  }, error => {
    if (abort.signal.aborted) return
    if (error instanceof WorkerTimeout) {
      callback({ code: grpc.status.DEADLINE_EXCEEDED, message: 'Compilation time limit exceeded' })
      return
    }
    console.error('Compiler worker failed:', error instanceof Error ? error.message : error)
    callback({ code: grpc.status.INTERNAL, message: 'Compilation infrastructure failed' })
  }).finally(() => {
    call.removeListener('cancelled', cancel)
    busy = false
  })
}

const definition = loadSync(join(__dirname, '../compiler.proto'))
const proto = grpc.loadPackageDefinition(definition) as unknown as {
  riscvcourse: { js: { v1: { Compiler: grpc.ServiceClientConstructor } } }
}
const { Compiler } = proto.riscvcourse.js.v1

const server = new grpc.Server({ 'grpc.max_receive_message_length': artifactLimit + 72 * 1024 })
server.addService(Compiler.service, { compile: compileRequest, run: runRequest })

const app = express()
app.disable('x-powered-by')
app.get('/health', (_request, response) => response.json({ status: 'ok', languages: ['js', 'ts', 'jn'] }))

server.bindAsync('0.0.0.0:8080', grpc.ServerCredentials.createInsecure(), error => {
  if (error) throw error
  app.listen(8081, '0.0.0.0')
})
