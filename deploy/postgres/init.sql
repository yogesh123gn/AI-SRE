-- One shared Postgres (pgvector image) for the demo databases and the copilot (low-RAM setup).
CREATE USER demo WITH PASSWORD 'demo';
CREATE DATABASE orders OWNER demo;
CREATE DATABASE payments OWNER demo;
CREATE DATABASE inventory OWNER demo;
CREATE USER copilot WITH PASSWORD 'copilot';
CREATE DATABASE copilot OWNER copilot;
\c copilot
CREATE EXTENSION IF NOT EXISTS vector;
