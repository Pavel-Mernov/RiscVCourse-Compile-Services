<?php

declare(strict_types=1);

namespace App;

use Rpc\Php\CompileRequest;
use Rpc\Php\CompileResponse;
use Spiral\RoadRunner\GRPC\ContextInterface;
use Spiral\RoadRunner\GRPC\ServiceInterface;

interface CompilerInterface extends ServiceInterface
{
    public const NAME = 'riscvcourse.php.v1.Compiler';

    public function Compile(ContextInterface $context, CompileRequest $request): CompileResponse;
}
