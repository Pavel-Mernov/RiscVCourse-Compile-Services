<?php

declare(strict_types=1);

namespace App;

use Rpc\Php\CompileRequest;
use Rpc\Php\CompileResponse;
use Rpc\Php\RunRequest;
use Rpc\Php\RunResponse;
use Spiral\RoadRunner\GRPC\ContextInterface;
use Spiral\RoadRunner\GRPC\ServiceInterface;

interface CompilerInterface extends ServiceInterface
{
    public const NAME = 'riscvcourse.php.v1.Compiler';

    public function Compile(ContextInterface $context, CompileRequest $request): CompileResponse;

    public function Run(ContextInterface $context, RunRequest $request): RunResponse;
}
