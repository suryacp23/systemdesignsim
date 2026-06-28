-- Insert a dummy user (password is 'password' encrypted with BCrypt)
INSERT INTO sim_users (id, name, email, password, created_at)
VALUES (
    '550e8400-e29b-41d4-a716-446655440000',
    'Test User',
    'test@example.com',
    '$2a$10$rY2/YQk2J.h0sA/1KjK42u/fB56.uFkL/z/G6w7/Y38Xv33zYt4oG',
    NOW()
) ON CONFLICT (email) DO NOTHING;

-- Insert dummy projects for the test user
INSERT INTO projects (id, title, description, owner_id, created_at, updated_at)
VALUES (
    '660e8400-e29b-41d4-a716-446655440001',
    'Netflix Architecture',
    'High level architecture for Netflix video streaming.',
    '550e8400-e29b-41d4-a716-446655440000',
    NOW(),
    NOW()
) ON CONFLICT (id) DO NOTHING;

INSERT INTO projects (id, title, description, owner_id, created_at, updated_at)
VALUES (
    '770e8400-e29b-41d4-a716-446655440002',
    'Uber System Design',
    'Ride sharing application design and components.',
    '550e8400-e29b-41d4-a716-446655440000',
    NOW(),
    NOW()
) ON CONFLICT (id) DO NOTHING;
