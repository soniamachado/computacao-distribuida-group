# Cron Distribuído — TP2 (ISEL, Computação Distribuída)

Sistema de agendamento periódico distribuído: um cliente regista tarefas por gRPC num grupo de réplicas do Scheduler; a réplica líder dispara as ocorrências, publica os jobs no RabbitMQ e um conjunto de Workers executa-os em contentores Docker sobre um diretório partilhado `/data` (GlusterFS na configuração final).

## Estrutura

```text
CronDistribuido_TP2/
├── contracts/                  # scheduler.proto (contrato gRPC)
├── scheduler/                  # Scheduler: estado, disparo, eleição e state transfer via Spread
│   └── libs/spread-5.0.1.jar   # API Java do Spread (não existe no Maven Central)
├── worker/                     # Worker RabbitMQ + execução Docker
├── client/                     # Cliente de consola gRPC
├── tasks/                      # Imagem tp2-tasks (report, archive, checksum)
├── data.zip                    # Dados de entrada fornecidos
├── deploy/                     # JARs executáveis para copiar para as VMs + SHA256SUMS
├── docs/                       # Enunciado, operação nas 3 VMs e notas de implementação
└── ficheiros Gradle da raiz
```

## Fases

### Fase 1 — gRPC, RabbitMQ e fluxo de mensagens
- Serviço gRPC `Scheduler`: `RegisterTask`, `TriggerNow`, `ListTasks`, `ListExecutions` e `WatchExecutions`.
- Exchange `jobs` (`direct`, routing key = tipo) com as filas duráveis `jobs.report`, `jobs.archive` e `jobs.checksum`; mensagens persistentes.
- Exchange `results` (`fanout`) ligada à fila `results`, consumida pelo Scheduler.
- Ocorrências em `t0 + k × interval_seconds`; `execId = taskId-scheduledTime`.

### Fase 2 — Execução real das tarefas
- Um contentor `tp2-tasks:1.0` por job, com `--input` e `--output` relativos a `/data`.
- Resultados em `/data/results/<taskId>/<scheduledTime>/`.
- O Worker publica o resultado e só depois faz ack do job (entrega *at-least-once*); o Scheduler trata resultados repetidos de forma idempotente.

### Fase 3 — Três réplicas do Scheduler com Spread
- As réplicas juntam-se ao grupo Spread `sched`; o líder é o membro com o menor nome e só existe com quórum (2 de 3).
- Apenas o líder dispara tarefas e consome a fila `results`.
- Estado replicado por mensagens com ordem total (`REGISTER`, `TRIGGER`, `DISPATCHED`, `FINAL_STATE`).
- Uma réplica que entra recebe o estado completo (*state transfer*) antes de responder a pedidos.
- Um novo líder retoma a partir do `k` replicado e dispara as ocorrências em atraso com o `scheduledTime` original.
- IDs de tarefa com o prefixo da réplica: `<réplica>-<contador>` (ex.: `s2-7`).

### Fase 4 — GlusterFS e Workers nas três VMs
- Volume `tp2vol` do tipo `replica 3`, um brick por VM, montado em `/data` nas três VMs.
- Cada VM corre uma réplica do Scheduler, o daemon Spread, um Worker e um brick; o RabbitMQ corre na VM1.

## Fiabilidade
- O Scheduler publica os jobs com *publisher confirms* e só depois difunde `DISPATCHED`.
- Os resultados incluem `task_id` e `scheduled_time`, o que permite reconstruir uma execução se o resultado chegar antes de `DISPATCHED`.
- Um resultado repetido não substitui um estado final já aplicado.
- Se uma falha fechar o canal de publicação do RabbitMQ, o Scheduler e o Worker recriam-no na publicação seguinte.
- Os JARs executáveis juntam o conteúdo dos ficheiros `META-INF/services` das dependências, necessário para o gRPC encontrar o *load balancer* `pick_first`.

## Requisitos
- JDK 21.
- Docker.
- RabbitMQ.
- Spread 5.0.1 (daemon).
- GlusterFS (fase 4).

> **Compilar o Spread com gcc ≥ 15:** o código do Spread 5.0.1 não compila com as opções por omissão destas versões. Usar:
> `./configure CFLAGS="-g -O2 -std=gnu17 -fcommon" && make && sudo make install && sudo ldconfig`

## Compilar

```bash
./gradlew clean build
```

Os JARs ficam em `scheduler/build/libs/`, `worker/build/libs/` e `client/build/libs/`.

## Preparar

```bash
docker build -t tp2-tasks:1.0 ./tasks
sudo unzip -o data.zip -d /data          # numa só VM: o GlusterFS replica para as outras
```

## Executar numa só máquina (fases 1 a 3)

Ficheiro `~/spread.conf`:

```text
Spread_Segment 127.0.0.255:4803 {
    localhost 127.0.0.1
}
```

Um terminal por componente, a partir da raiz do projeto:

```bash
docker run -d --name rabbit-tp2 -p 5672:5672 rabbitmq:3-management
spread -n localhost -c ~/spread.conf
java -jar scheduler/build/libs/scheduler.jar s1 4803@localhost amqp://guest:guest@localhost:5672 50051
java -jar scheduler/build/libs/scheduler.jar s2 4803@localhost amqp://guest:guest@localhost:5672 50052
java -jar scheduler/build/libs/scheduler.jar s3 4803@localhost amqp://guest:guest@localhost:5672 50053
DATA_DIR=$PWD/data java -jar worker/build/libs/worker.jar w1 amqp://guest:guest@localhost:5672 docker
java -jar client/build/libs/client.jar localhost:50051
```

Com `DATA_DIR=$PWD/data`, os dados de entrada são descomprimidos para `data/` na raiz do projeto (`unzip -o data.zip -d data`).

## Executar nas três VMs (fase 4)

Seguir [`docs/OPERACAO_3_VMS.md`](docs/OPERACAO_3_VMS.md): RabbitMQ na VM1, daemon Spread e réplica do Scheduler em cada VM, Workers distribuídos e `/data` no GlusterFS. Os JARs a copiar para as VMs estão em `deploy/`; confirmar a cópia com `sha256sum -c SHA256SUMS`.

## Cliente

```text
registar <report|archive|checksum> <segundos> <input_dir>
agora <taskId>
tarefas
historico <taskId>
sair
```

Exemplo: `registar report 30 /data/input/sales`. As mudanças de estado das execuções aparecem em direto (`WatchExecutions`).

## Opções do Worker para demonstrações

| Variável | Efeito |
|---|---|
| `DATA_DIR` | diretório montado em `/data` nos contentores (por omissão `/data`) |
| `JOB_DURATION=N` | cada tarefa demora pelo menos N segundos (`--duration`) |
| `JOB_FAIL=true` | força a falha das tarefas (`--fail`) |

Modo `log` (fase 1): omitir o terceiro argumento do Worker; os jobs são apenas registados.
