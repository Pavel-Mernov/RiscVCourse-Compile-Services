import * as grpc from '@grpc/grpc-js'
import { createConnection } from 'node:net'
import { artifactLimit } from './compiler'

interface RunRequest { javascript?: string; moduleFormat?: string; input?: string; timeoutMs?: number }
interface RunResult { output?: Buffer; error?: Buffer; timedOut?: boolean }

const streamLimit = 64 * 1024
const responseLimit = 9 + streamLimit * 2

async function exchange(path: string, payload: Buffer, signal: AbortSignal): Promise<Buffer> {
  const socket = createConnection({ path, signal }, () => socket.end(payload))
  try {
    const chunks: Buffer[] = []
    let size = 0
    for await (const chunk of socket) {
      size += chunk.length
      if (size > responseLimit) throw new Error('Runner response exceeds the limit')
      chunks.push(chunk)
    }
    return Buffer.concat(chunks, size)
  } finally {
    socket.destroy()
  }
}

function unpack(reply: Buffer): { status: number; output: Buffer; error: Buffer } {
  if (reply.length < 9) throw new Error('Incomplete runner response')
  const outputSize = reply.readUInt32BE(1)
  const errorOffset = 5 + outputSize
  if (outputSize > streamLimit || errorOffset + 4 > reply.length) throw new Error('Invalid runner output length')
  const errorSize = reply.readUInt32BE(errorOffset)
  if (errorSize > streamLimit || errorOffset + 4 + errorSize !== reply.length) throw new Error('Invalid runner error length')
  return { status: reply[0], output: reply.subarray(5, errorOffset), error: reply.subarray(errorOffset + 4) }
}

export const runRequest: grpc.handleUnaryCall<RunRequest, RunResult> = (call, callback) => {
  const { javascript = '', input = '', moduleFormat, timeoutMs = 25_000 } = call.request
  const kind = moduleFormat === 'commonjs' ? 6 : moduleFormat === 'module' ? 7 : undefined
  const artifact = Buffer.from(javascript || '\n')
  const stdin = Buffer.from(input)
  if (!kind || artifact.length > artifactLimit || stdin.length > streamLimit || timeoutMs < 1 || timeoutMs > 60_000) {
    callback({ code: grpc.status.INVALID_ARGUMENT, message: 'Invalid JavaScript artifact, input or time limit' })
    return
  }
  const path = process.env.JS_RUNNER_SOCKET
  if (!path) {
    callback({ code: grpc.status.UNAVAILABLE, message: 'JavaScript runner is not configured' })
    return
  }

  const header = Buffer.alloc(13)
  header.writeUInt32BE(timeoutMs, 0)
  header.writeUInt8(kind, 4)
  header.writeUInt32BE(artifact.length, 5)
  header.writeUInt32BE(stdin.length, 9)

  const cancellation = new AbortController()
  const abort = () => cancellation.abort()
  call.once('cancelled', abort)
  if (call.cancelled) abort()
  const deadline = AbortSignal.timeout(timeoutMs + 4000)
  const signal = AbortSignal.any([cancellation.signal, deadline])

  void exchange(path, Buffer.concat([header, artifact, stdin]), signal).then(reply => {
    if (cancellation.signal.aborted) return
    const { status, output, error } = unpack(reply)
    switch (status) {
      case 0: callback(null, { output }); return
      case 1: callback(null, { output, error: error.length ? error : Buffer.from('Program failed') }); return
      case 2: callback(null, { timedOut: true }); return
      case 4: callback({ code: grpc.status.RESOURCE_EXHAUSTED, message: 'Sandbox runner busy' }); return
      default: callback({ code: grpc.status.UNAVAILABLE, message: 'JavaScript sandbox unavailable' }); return
    }
  }).catch(() => {
    if (cancellation.signal.aborted) return
    callback(deadline.aborted
      ? { code: grpc.status.DEADLINE_EXCEEDED, message: 'JavaScript runner did not respond in time' }
      : { code: grpc.status.UNAVAILABLE, message: 'JavaScript runner disconnected' })
  }).finally(() => call.removeListener('cancelled', abort))
}
