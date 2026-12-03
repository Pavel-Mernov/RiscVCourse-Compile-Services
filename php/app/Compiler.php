<?php

declare(strict_types=1);

namespace App;

use Rpc\Php\CompileRequest;
use Rpc\Php\CompileResponse;
use Rpc\Php\RunRequest;
use Rpc\Php\RunResponse;
use Spiral\RoadRunner\GRPC\ContextInterface;
use Spiral\RoadRunner\GRPC\Exception\GRPCException;
use Spiral\RoadRunner\GRPC\StatusCode;
use Symfony\Component\Process\Exception\ProcessTimedOutException;
use Symfony\Component\Process\Process;

final class Compiler implements CompilerInterface
{
    public function __construct(private readonly SandboxRunner $runner)
    {
    }

    public function Run(ContextInterface $context, RunRequest $request): RunResponse
    {
        return $this->runner->run($request);
    }

    public function Compile(ContextInterface $context, CompileRequest $request): CompileResponse
    {
        $code = $request->getCode();
        $timeoutMs = $request->hasTimeoutMs() ? $request->getTimeoutMs() : 25_000;

        if (trim($code) === '' || strlen($code) > 64 * 1024) {
            throw GRPCException::create('PHP source must contain 1 to 65536 bytes', StatusCode::INVALID_ARGUMENT);
        }
        if ($timeoutMs < 1 || $timeoutMs > 60_000) {
            throw GRPCException::create('timeout_ms must be 1 to 60000', StatusCode::INVALID_ARGUMENT);
        }
        if (!preg_match('/\A(?:\xEF\xBB\xBF)?\s*<\?php(?=\s|\z)/i', $code)) {
            return (new CompileResponse())->setDiagnostics('PHP source must start with <?php');
        }

        $process = new Process(
            [PHP_BINARY, '-n', '-d', 'memory_limit=32M', '-d', 'display_errors=stderr', '-l'],
            input: $code,
            timeout: $timeoutMs / 1000,
        );
        try {
            $process->run();
        } catch (ProcessTimedOutException) {
            throw GRPCException::create('PHP syntax check timed out', StatusCode::DEADLINE_EXCEEDED);
        }

        if ($process->isSuccessful()) {
            return (new CompileResponse())->setSuccess(true);
        }
        if ($process->getExitCode() !== 255) {
            error_log('PHP lint exited with status '.$process->getExitCode());
            throw GRPCException::create('PHP syntax checker failed', StatusCode::INTERNAL);
        }

        $diagnostics = trim($process->getErrorOutput()) ?: 'PHP syntax check failed';
        return (new CompileResponse())->setDiagnostics(mb_strcut(mb_scrub($diagnostics, 'UTF-8'), 0, 8000, 'UTF-8'));
    }
}
