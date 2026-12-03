<?php

declare(strict_types=1);

use App\Compiler;
use App\CompilerInterface;
use Illuminate\Foundation\Application;
use Spiral\RoadRunner\GRPC\Invoker;
use Spiral\RoadRunner\GRPC\Server;
use Spiral\RoadRunner\Worker;

require __DIR__.'/vendor/autoload.php';

$app = new Application(__DIR__);
$server = new Server(new Invoker());
$server->registerService(CompilerInterface::class, $app->make(Compiler::class));
$server->serve(Worker::create());
