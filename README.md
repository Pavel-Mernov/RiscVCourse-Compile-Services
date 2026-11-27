# RiscVCourse compile services

Independent compilation services live in their own subdirectories.

- [`riscv/`](riscv/) — Spring Boot/Kotlin RISC-V compiler powered by RARS.

The root `docker-compose.yml` deploys the services and points each build at its subdirectory.
