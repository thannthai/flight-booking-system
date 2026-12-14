-- DemoFlightWriter can create fallback aircraft once the template airlines exist.
INSERT INTO airlines (code, name)
VALUES ('VN', 'Vietnam Airlines'), ('VJ', 'VietJet Air'), ('QH', 'Bamboo Airways')
ON CONFLICT (code) DO NOTHING;
