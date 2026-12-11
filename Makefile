COMPOSE = docker compose -p flagshipday2worker
.PHONY: up m1 contract-test
up:
	$(COMPOSE) up -d --build
contract-test:
	python3 contract/check_contract.py --local-url http://127.0.0.1:18303
m1:
	python3 check_leases.py

.PHONY: m3-integration
m3-integration:
	python3 integration/verify.py

# JUnit 5 + Testcontainers. Uses host Maven when present (CI); otherwise runs Maven in Docker
# with the Docker socket mounted so Testcontainers can start PostgreSQL.
.PHONY: test
test:
	@if command -v mvn >/dev/null 2>&1; then mvn -B test; else \
	docker run --rm -v "$(CURDIR)":/app -w /app -v flagship-worker-m2:/root/.m2 \
	  -v /var/run/docker.sock:/var/run/docker.sock \
	  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
	  -e TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock \
	  maven:3.9-eclipse-temurin-21 mvn -B test; fi

# M4 timed comparison of retry policies: SEED=42 (JOBS=200, 20% dropped responses) -> reports/recovery.md
SEED ?= 42
.PHONY: m4
m4:
	docker run --rm -v "$(CURDIR)":/app -w /app -v flagship-worker-m2:/root/.m2 \
	  -v /var/run/docker.sock:/var/run/docker.sock \
	  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
	  -e TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock \
	  maven:3.9-eclipse-temurin-21 mvn -B -q test -Dtest='RecoveryBench*Test' -Dm4=true -Dseed=$(SEED) -Dsurefire.failIfNoSpecifiedTests=false
	python3 scripts/recovery_report.py
