-- Login with email or phone number + password.
-- Accounts are looked up by phone in one stored form: 10 digits starting with
-- 97 or 98 (no +977, spaces or dashes). Sign-up has always validated that, so
-- this only tidies any row stored another way, where the tidy form is free.
UPDATE users u
SET phone = t.clean
FROM (
    SELECT id,
           regexp_replace(
               regexp_replace(phone, '[\s().-]', '', 'g'),
               '^(\+977|00977)', '') AS clean
    FROM users
) t
WHERE u.id = t.id
  AND t.clean <> u.phone
  AND t.clean ~ '^(97|98)[0-9]{8}$'
  AND NOT EXISTS (SELECT 1 FROM users x WHERE x.phone = t.clean);

-- From now on every row must be in that form. Added only when every existing
-- row already is: a CHECK applies to updates too, so an old untidy row would
-- otherwise make any change to that account fail (sign-up validation still
-- keeps new numbers in this form either way).
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM users WHERE phone !~ '^(97|98)[0-9]{8}$') THEN
        ALTER TABLE users
            ADD CONSTRAINT ck_users_phone_format CHECK (phone ~ '^(97|98)[0-9]{8}$');
    ELSE
        RAISE NOTICE 'ck_users_phone_format not added: some phone numbers are not 10-digit Nepal mobiles';
    END IF;
END $$;
