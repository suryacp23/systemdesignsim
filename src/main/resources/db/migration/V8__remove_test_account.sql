-- V4 created an account whose password hash is public in this repository.

-- Nobody used it: remove it, together with its two empty sample projects.
DELETE FROM sim_users u
WHERE u.id = '550e8400-e29b-41d4-a716-446655440000'
  AND NOT EXISTS (
    SELECT 1 FROM projects p
    WHERE p.owner_id = u.id
      AND (p.diagram_json IS NOT NULL
           OR p.id NOT IN ('660e8400-e29b-41d4-a716-446655440001', '770e8400-e29b-41d4-a716-446655440002'))
  );

-- Somebody did: keep their work, but let no one sign in with the public password.
UPDATE sim_users
SET password = 'disabled'
WHERE id = '550e8400-e29b-41d4-a716-446655440000'
  AND password = '$2a$10$rY2/YQk2J.h0sA/1KjK42u/fB56.uFkL/z/G6w7/Y38Xv33zYt4oG';
