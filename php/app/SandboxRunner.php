<?php

declare(strict_types=1);

namespace App;

use Rpc\Php\RunRequest;
use Rpc\Php\RunResponse;
use Spiral\RoadRunner\GRPC\Exception\GRPCException;
use Spiral\RoadRunner\GRPC\StatusCode;

final class SandboxRunner
{
    public function run(RunRequest $request): RunResponse
    {
        $code = $request->getCode();
        $input = $request->getInput();
        $timeoutMs = $request->hasTimeoutMs() ? $request->getTimeoutMs() : 25_000;
        if (trim($code) === '' || strlen($code) > 65536 || strlen($input) > 65536 ||
            $timeoutMs < 1 || $timeoutMs > 60_000) {
            throw GRPCException::create('Invalid PHP source, input or time limit', StatusCode::INVALID_ARGUMENT);
        }

        $path = getenv('PHP_RUNNER_SOCKET');
        $socket = $path ? @stream_socket_client('unix://'.$path, timeout: 1) : false;
        if ($socket === false) {
            throw GRPCException::create('PHP runner unavailable', StatusCode::UNAVAILABLE);
        }

        try {
            stream_set_timeout($socket, (int) ceil($timeoutMs / 1000) + 4);
            $payload = pack('NCNN', $timeoutMs, 3, strlen($code), strlen($input)).$code.$input;
            for ($offset = 0; $offset < strlen($payload); $offset += $written) {
                $written = @fwrite($socket, substr($payload, $offset));
                if (!$written) {
                    throw GRPCException::create('PHP runner disconnected', StatusCode::UNAVAILABLE);
                }
            }
            stream_socket_shutdown($socket, STREAM_SHUT_WR);
            $status = ord($this->readExact($socket, 1));
            $output = $this->readOutput($socket);
            $error = $this->readOutput($socket);

            return match ($status) {
                0 => (new RunResponse())->setOutput($output),
                1 => (new RunResponse())->setOutput($output)->setError($error ?: 'PHP program failed'),
                2 => (new RunResponse())->setTimedOut(true),
                4 => throw GRPCException::create('Sandbox runner busy', StatusCode::RESOURCE_EXHAUSTED),
                default => throw GRPCException::create('PHP sandbox unavailable', StatusCode::UNAVAILABLE),
            };
        } finally {
            fclose($socket);
        }
    }

    private function readOutput($socket): string
    {
        $length = unpack('Nlength', $this->readExact($socket, 4))['length'];
        if ($length > 65536) {
            throw GRPCException::create('Invalid PHP runner response length', StatusCode::INTERNAL);
        }
        return mb_scrub($this->readExact($socket, $length), 'UTF-8');
    }

    private function readExact($socket, int $length): string
    {
        $value = stream_get_contents($socket, $length);
        if ($value === false || strlen($value) !== $length) {
            throw GRPCException::create('Incomplete PHP runner response', StatusCode::UNAVAILABLE);
        }
        return $value;
    }
}
