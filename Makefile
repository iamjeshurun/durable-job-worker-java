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
